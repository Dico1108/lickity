package dev.lickity.launcher.install

import dev.lickity.launcher.net.ExpectedHash
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One file to fetch and verify. */
internal data class FileTask(val url: String, val dest: Path, val expected: ExpectedHash)

/** Fetches and verifies files in parallel. */
internal object Downloads {
    /** Download threads: enough to hide network latency without flooding the connection. */
    private const val WORKERS = 8

    /** After a failure, how long to wait for cancelled downloads to stop before [fetchAll] returns. */
    private const val SHUTDOWN_WAIT_SECONDS = 15L

    /**
     * Fetches and verifies [tasks] on a small pool of threads. Each destination is fetched once, even when several
     * asset names share one hash, because two writers on one file would race. The first failure is rethrown and the
     * remaining work is cancelled. Files that are already verified are skipped.
     */
    fun fetchAll(tasks: List<FileTask>, cache: VerifiedFiles, log: (String) -> Unit) {
        val byDest = LinkedHashMap<Path, FileTask>()
        for (t in tasks) {
            val key = t.dest.toAbsolutePath().normalize()
            val prior = byDest.putIfAbsent(key, t) ?: continue
            require(prior.expected.algo == t.expected.algo && prior.expected.normalized == t.expected.normalized) {
                "Two different files are expected at $key"
            }
        }
        val unique = byDest.values.toList()
        if (unique.isEmpty()) return
        log("Checking ${unique.size} files")

        val pool = Executors.newFixedThreadPool(WORKERS) { r ->
            Thread(r, "lickity-download").apply { isDaemon = true }
        }
        val futures = unique.map { t -> pool.submit<Unit> { cache.fetchVerified(t.url, t.dest, t.expected) } }
        try {
            var done = 0
            for (future in futures) {
                try {
                    future.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
                done++
                if (done % 500 == 0) log("Verified $done / ${unique.size} files")
            }
        } catch (e: Throwable) {
            futures.forEach { it.cancel(true) }
            throw e
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)
        }
    }
}
