package dev.lickity.launcher.install

import dev.lickity.launcher.io.writeAtomic
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Http
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers which files were verified, against which expected hash, and with which size and modification time.
 *
 * A file whose size, modification time, and recorded hash all still match is treated as verified without being
 * read again. That is what makes a warm start fast: about 4,000 files are checked by their attributes, not by
 * hashing their contents. Any change to a file's size or modification time makes it verify again.
 *
 * Trust: a change that keeps both the size and the modification time is not noticed. Anyone who can make that
 * change can already replace the launcher or the mods, so this does not widen what a local attacker can do.
 * A missing or damaged cache only costs time, because every file is verified again.
 */
internal class VerifiedFiles private constructor(private val file: Path) {
    private data class Entry(val size: Long, val mtime: Long, val algo: HashAlgo, val hex: String)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Set when an entry changes, so a run that verified nothing new does not rewrite the file. */
    @Volatile
    private var dirty = false

    /** True if [path] was verified against exactly [expected] and has not changed since. */
    fun isCurrent(path: Path, expected: ExpectedHash): Boolean {
        val entry = unchangedEntry(path) ?: return false
        return entry.algo == expected.algo && entry.hex == expected.normalized
    }

    /** The hash [path] was last verified against, if it has not changed since. */
    fun lastVerified(path: Path): ExpectedHash? {
        val entry = unchangedEntry(path) ?: return null
        return ExpectedHash(entry.algo, entry.hex)
    }

    /** Records that [path] now holds the bytes [expected] describes. Call right after a verified write. */
    fun record(path: Path, expected: ExpectedHash) {
        entries[key(path)] = Entry(Files.size(path), mtimeOf(path), expected.algo, expected.normalized)
        dirty = true
    }

    /** Verifies [dest] with [Http.downloadVerified], unless the cache already vouches for it. */
    fun fetchVerified(url: String, dest: Path, expected: ExpectedHash) {
        if (isCurrent(dest, expected)) return
        Http.downloadVerified(url, dest, expected)
        record(dest, expected)
    }

    /** Forgets every file under [folder]. Call this when the folder is removed, so its entries do not pile up in the cache. */
    fun forgetFolder(folder: Path) {
        val prefix = key(folder) + FileSystems.getDefault().separator
        if (entries.keys.removeIf { it.startsWith(prefix) }) dirty = true
    }

    /** Writes the cache to disk. Failures are ignored: the cache is an optimization only. */
    fun save() {
        if (!dirty) return
        // Cleared before the snapshot, so a change made while saving is written by the next save.
        dirty = false
        val text = entries.entries.sortedBy { it.key }.joinToString(separator = "") { (path, e) ->
            listOf(path, e.size, e.mtime, e.algo.name, e.hex).joinToString(separator = "\t", postfix = "\n")
        }
        try {
            writeAtomic(file, text.toByteArray(Charsets.UTF_8))
        } catch (ignored: IOException) {
            // Best effort: a missing cache only costs time on the next start. The change stays pending for the next save.
            dirty = true
        }
    }

    private fun unchangedEntry(path: Path): Entry? {
        val entry = entries[key(path)] ?: return null
        return try {
            if (Files.size(path) == entry.size && mtimeOf(path) == entry.mtime) entry else null
        } catch (ignored: IOException) {
            null
        }
    }

    private fun key(path: Path): String = path.toAbsolutePath().normalize().toString()

    private fun mtimeOf(path: Path): Long = Files.getLastModifiedTime(path).toMillis()

    companion object {
        private const val FILE_NAME = ".lickity-verified"

        /** Loads the cache stored in [folder], or an empty cache if there is none or it cannot be read. */
        fun open(folder: Path): VerifiedFiles {
            val cache = VerifiedFiles(folder.resolve(FILE_NAME))
            if (!Files.isRegularFile(cache.file)) return cache
            try {
                for (line in Files.readAllLines(cache.file)) {
                    val parts = line.split('\t')
                    if (parts.size != 5) continue
                    val algo = HashAlgo.entries.firstOrNull { it.name == parts[3] } ?: continue
                    val size = parts[1].toLongOrNull() ?: continue
                    val mtime = parts[2].toLongOrNull() ?: continue
                    cache.entries[parts[0]] = Entry(size, mtime, algo, parts[4])
                }
            } catch (ignored: IOException) {
                // Unreadable cache: start empty. Every file is verified again.
            }
            return cache
        }
    }
}
