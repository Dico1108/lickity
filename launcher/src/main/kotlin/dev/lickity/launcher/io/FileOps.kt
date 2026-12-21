package dev.lickity.launcher.io

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Writes [bytes] to [path] through a temp file in the same folder, then renames it over the target.
 * A reader never sees a half-written file, and a crash during the write leaves the old file intact.
 */
fun writeAtomic(path: Path, bytes: ByteArray) {
    val parent = path.toAbsolutePath().parent
    if (parent != null) Files.createDirectories(parent)
    val temp = path.resolveSibling(path.fileName.toString() + ".tmp")
    try {
        Files.write(temp, bytes)
        Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        runCatching { Files.deleteIfExists(temp) }
    }
}

/** Deletes [path] and everything under it. Symbolic links are removed themselves and never followed. */
fun deleteRecursively(path: Path) {
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
    Files.walk(path).use { stream ->
        stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
}

/**
 * Renames [path] to a free name next to it, so a damaged file is kept for inspection instead of being
 * overwritten. Returns the new path, or null if no name could be used.
 */
fun moveAside(path: Path): Path? {
    for (n in 1..999) {
        val aside = path.resolveSibling(path.fileName.toString() + ".damaged-$n")
        if (!Files.exists(aside, LinkOption.NOFOLLOW_LINKS)) {
            return try {
                Files.move(path, aside)
                aside
            } catch (ignored: IOException) {
                null
            }
        }
    }
    return null
}
