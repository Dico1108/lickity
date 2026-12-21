package dev.lickity.launcher.net

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Thin wrapper over the JDK HTTP client. No third-party HTTP dependency.
 *
 * Two clients are used. Public downloads follow redirects, because CDNs use them. Requests that carry tokens
 * or credentials never follow redirects, so a token is never sent to a host the server redirected to.
 */
object Http {
    private val publicClient: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20))
        .build()

    private val sensitiveClient: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(20))
        .build()

    /** A download that makes no progress for this long is cut off, so a stalled connection cannot hang the launcher. */
    private const val IDLE_LIMIT_NANOS = 120_000_000_000L

    /** Windows can refuse a rename for a moment while antivirus scans a new file. These limits bound the retries. */
    private const val MOVE_ATTEMPTS = 5
    private const val MOVE_RETRY_MS = 200L

    private val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "lickity-http-watchdog").apply { isDaemon = true }
    }

    private val HEX = HexFormat.of()

    data class Result(val status: Int, val body: String)

    /**
     * GET request. [sensitive] requests never follow redirects. It defaults to true when headers are sent,
     * because the headers this launcher sends carry tokens.
     */
    fun get(url: String, headers: Map<String, String> = emptyMap(), sensitive: Boolean = headers.isNotEmpty()): Result {
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET()
        headers.forEach { (name, value) -> request.header(name, value) }
        val client = if (sensitive) sensitiveClient else publicClient
        val resp = client.send(request.build(), HttpResponse.BodyHandlers.ofString())
        return Result(resp.statusCode(), resp.body())
    }

    fun postForm(url: String, form: Map<String, String>): Result {
        val body = form.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val resp = sensitiveClient.send(request, HttpResponse.BodyHandlers.ofString())
        return Result(resp.statusCode(), resp.body())
    }

    fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): Result {
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
        headers.forEach { (name, value) -> request.header(name, value) }
        val resp = sensitiveClient.send(
            request.POST(HttpRequest.BodyPublishers.ofString(json)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        return Result(resp.statusCode(), resp.body())
    }

    /**
     * Downloads [url] to [dest] and checks it against [expected]. If [dest] already matches, nothing is downloaded.
     * Otherwise the bytes are hashed while they stream into a temp file, and only a matching file is moved into place.
     */
    fun downloadVerified(url: String, dest: Path, expected: ExpectedHash) {
        if (Hashing.matches(dest, expected)) return
        val folder = dest.toAbsolutePath().parent ?: throw IOException("Bad destination path: $dest")
        Files.createDirectories(folder)
        // A unique temp name per download, so two downloads of the same file never share one temp file.
        val temp = Files.createTempFile(folder, dest.fileName.toString() + ".", ".part")
        try {
            val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(10)).GET().build()
            val resp = publicClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
            if (resp.statusCode() !in 200..299) {
                resp.body().close()
                throw IOException("HTTP ${resp.statusCode()} while downloading ${dest.fileName}")
            }
            val digest = MessageDigest.getInstance(expected.algo.jcaName)
            resp.body().use { raw -> copyWithIdleLimit(raw, temp, digest) }
            val actual = HEX.formatHex(digest.digest())
            check(actual == expected.normalized) {
                "Hash mismatch for ${dest.fileName}: expected ${expected.normalized}, got $actual"
            }
            moveIntoPlace(temp, dest)
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
    }

    /** Renames [from] over [to] atomically, retrying briefly if Windows reports the file as locked. */
    private fun moveIntoPlace(from: Path, to: Path) {
        for (attempt in 1..MOVE_ATTEMPTS) {
            try {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                return
            } catch (e: AccessDeniedException) {
                if (attempt == MOVE_ATTEMPTS) throw e
                Thread.sleep(MOVE_RETRY_MS * attempt)
            }
        }
    }

    /** Copies [raw] to [temp], feeding every byte into [digest]. Cuts the transfer off after an idle limit. */
    private fun copyWithIdleLimit(raw: InputStream, temp: Path, digest: MessageDigest) {
        val lastProgress = AtomicLong(System.nanoTime())
        val tracked = object : FilterInputStream(raw) {
            override fun read(): Int = super.read().also { if (it >= 0) lastProgress.set(System.nanoTime()) }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it > 0) lastProgress.set(System.nanoTime()) }
        }
        val guard = watchdog.scheduleAtFixedRate({
            if (System.nanoTime() - lastProgress.get() > IDLE_LIMIT_NANOS) runCatching { raw.close() }
        }, 5, 5, TimeUnit.SECONDS)
        try {
            DigestInputStream(tracked, digest).use { input ->
                Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            guard.cancel(false)
        }
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, Charsets.UTF_8)
}
