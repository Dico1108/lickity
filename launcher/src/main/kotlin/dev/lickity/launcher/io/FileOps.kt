package dev.lickity.launcher.io

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.CopyOption
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Writes [bytes] to [path] through a temp file in the same folder, then renames it over the target.
 * The temp file gets a name unique to this call, so concurrent writers never share one, and an unrelated
 * "<name>.tmp" file is left alone. The data is flushed to disk before the rename, and the rename is retried briefly
 * when Windows refuses it because a virus scanner holds the new file. A reader never sees a half-written file, and a
 * crash during the write leaves the old file intact.
 */
fun writeAtomic(path: Path, bytes: ByteArray) {
    val parent = path.toAbsolutePath().parent
    if (parent != null) Files.createDirectories(parent)
    if (parent != null) removeOrphanedTempFiles(parent, path.fileName.toString())
    val temp = Files.createTempFile(parent, path.fileName.toString() + ".", ".tmp")
    try {
        FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                channel.write(buffer)
            }
            channel.force(true)
        }
        moveWithRetry(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        runCatching { Files.deleteIfExists(temp) }
    }
}

/** A temp file older than this was left by a write that never finished, because a write takes well under a second. */
private const val ORPHAN_AFTER_MILLIS = 60L * 60 * 1000

/**
 * Removes the temp files that [writeAtomic] left in [folder] for [name] when the process died during a write. Only names
 * of the form "<name>.<digits>.tmp" are considered, and only if they are over an hour old, so a write in progress is never
 * touched. A file that cannot be removed is skipped.
 */
private fun removeOrphanedTempFiles(folder: Path, name: String) {
    if (!Files.isDirectory(folder)) return
    val tempName = Regex(Regex.escape("$name.") + "\\d+\\.tmp")
    val cutoff = System.currentTimeMillis() - ORPHAN_AFTER_MILLIS
    Files.newDirectoryStream(folder).use { entries ->
        for (entry in entries) {
            if (!tempName.matches(entry.fileName.toString())) continue
            try {
                if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS) &&
                    Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis() < cutoff
                ) {
                    Files.deleteIfExists(entry)
                }
            } catch (ignored: IOException) {
                // Skipped. The next write tries again.
            }
        }
    }
}

/**
 * Deletes [path] and everything under it. Symbolic links and junctions are removed themselves and never followed, so
 * the files they point to are left alone. An entry that another launcher window removes first is skipped. A folder that
 * is already gone is not an error.
 */
fun deleteRecursively(path: Path) {
    // Reverse order lists every entry before the folder that holds it, so each folder is empty when it is deleted.
    for (entry in listTree(path).sortedDescending()) {
        Files.deleteIfExists(entry)
    }
}

/**
 * Flushes every regular file under [root] to disk. Call this before a folder is published, so the rename can never
 * reach the disk before the file contents do. Links are not followed.
 */
fun syncTree(root: Path) {
    for (file in listTree(root)) {
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) syncFile(file)
    }
}

/**
 * Flushes one file. A virus scanner can hold a new file open for a moment, which refuses the write handle, so the flush
 * is tried again after a pause. A file that this user cannot write (possible in a tar archive) is flushed through a
 * read-only handle, which Linux and macOS allow. A file that has already disappeared has no data to flush.
 */
private fun syncFile(file: Path) {
    for (attempt in 1..MOVE_ATTEMPTS) {
        try {
            flush(file)
            return
        } catch (ignored: NoSuchFileException) {
            return
        } catch (e: IOException) {
            if (!isLockedByAnotherProgram(e) || attempt == MOVE_ATTEMPTS) throw e
            Thread.sleep(MOVE_RETRY_MS * attempt)
        }
    }
}

private fun flush(file: Path) {
    val channel = try {
        FileChannel.open(file, StandardOpenOption.WRITE)
    } catch (e: AccessDeniedException) {
        // A file that another program holds is retried by the caller. Only a file this user cannot write gets the
        // read-only handle.
        if (Files.isWritable(file)) throw e
        FileChannel.open(file, StandardOpenOption.READ)
    }
    channel.use { it.force(true) }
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

/** Windows can refuse a rename for a moment while antivirus scans a new file. These limits bound the retries. */
private const val MOVE_ATTEMPTS = 5
private const val MOVE_RETRY_MS = 200L

/**
 * Moves [source] to [target] with [options], retrying briefly while Windows reports the file as locked. When the
 * attempts run out, the last exception is rethrown. Other failures, such as a missing source, are thrown at once.
 */
fun moveWithRetry(source: Path, target: Path, vararg options: CopyOption) {
    for (attempt in 1..MOVE_ATTEMPTS) {
        try {
            Files.move(source, target, *options)
            return
        } catch (e: IOException) {
            if (!isLockedByAnotherProgram(e) || attempt == MOVE_ATTEMPTS) throw e
            Thread.sleep(MOVE_RETRY_MS * attempt)
        }
    }
}

/**
 * True for the failures that a short wait can clear. Windows reports a file held open by another program either as
 * [AccessDeniedException] or as a plain [FileSystemException] (a sharing violation). The subclasses of
 * [FileSystemException], such as NoSuchFileException or FileAlreadyExistsException, do not change in a moment, so
 * they are not retried.
 */
internal fun isLockedByAnotherProgram(e: IOException): Boolean =
    e is AccessDeniedException || e.javaClass == FileSystemException::class.java

/** Move attempts made by [publishDirectory]. */
private const val PUBLISH_ATTEMPTS = 5

/** The pause before a retry is this many milliseconds times the number of the attempt that failed. */
private const val PUBLISH_RETRY_MS = 250L

/**
 * Publishes the finished folder [staging] as [target] and returns [target]. The move never replaces a folder that
 * is already there. If the move fails and [isComplete] accepts [target], another launcher finished first, so
 * [staging] is discarded and that folder is used. Otherwise a stale or damaged [target] is removed and the move is
 * tried again after a pause, because antivirus can hold a file in [staging] open for a moment. Up to five attempts
 * are made in all. If [isComplete] throws, its state is unknown, so [target] is kept and the publish fails with an
 * error that names it. [completeMarker] is the name of the file that [isComplete] looks for: when [target] is removed,
 * that file goes first, so a removal that stops partway cannot leave a folder that still looks complete.
 */
fun publishDirectory(staging: Path, target: Path, completeMarker: String, isComplete: (Path) -> Boolean): Path =
    publishWith(staging, target, completeMarker, isComplete) { from, to -> Files.move(from, to) }

/** [publishDirectory] with the move passed in, so a test can make the move fail on purpose. */
internal fun publishWith(
    staging: Path,
    target: Path,
    completeMarker: String,
    isComplete: (Path) -> Boolean,
    move: (Path, Path) -> Unit,
): Path {
    // A removal of the stale target that failed on the previous attempt. The last attempt reports it, since it explains why.
    var removalFailure: IOException? = null
    for (attempt in 1..PUBLISH_ATTEMPTS) {
        try {
            move(staging, target)
            return target
        } catch (e: IOException) {
            // A check that throws cannot say whether the target is complete, so the target is kept and the publish fails.
            val targetIsDirectory = try {
                isDirectoryChecked(target)
            } catch (checkFailure: IOException) {
                throw keptTarget(target, checkFailure, e, removalFailure)
            }
            if (targetIsDirectory) {
                val complete = try {
                    isComplete(target)
                } catch (checkFailure: Exception) {
                    throw keptTarget(target, checkFailure, e, removalFailure)
                }
                if (complete) {
                    // The finished folder is what matters, so a failure to remove our copy is not reported.
                    runCatching { deleteRecursively(staging) }
                    return target
                }
            }
            if (attempt == PUBLISH_ATTEMPTS) {
                // The move that ended the last attempt is the error to report. An earlier removal failure is attached to it.
                removalFailure?.let { e.addSuppressed(it) }
                throw e
            }
            // The removal is inside the retry: antivirus can hold a file in a stale target open, so the removal can fail
            // at first and succeed after the pause.
            removalFailure = try {
                removeStaleTarget(target, completeMarker)
                null
            } catch (failure: IOException) {
                failure
            }
            Thread.sleep(PUBLISH_RETRY_MS * attempt)
        }
    }
    error("Unreachable: the last attempt either returns or throws")
}

/**
 * The error for a target that is kept because a check could not run. [moveFailure] is attached to it, and so is
 * [removalFailure], the failure of the removal before this attempt, when there was one, so the cause is not lost.
 */
private fun keptTarget(
    target: Path,
    checkFailure: Exception,
    moveFailure: IOException,
    removalFailure: IOException?,
): IOException {
    val kept = IOException(
        "Could not check $target, so it was kept. Try again; if it keeps failing, delete that folder " +
            "and the launcher installs it again.",
        checkFailure,
    )
    kept.addSuppressed(moveFailure)
    removalFailure?.let { kept.addSuppressed(it) }
    return kept
}

/**
 * Removes a stale [target]. The completion [completeMarker] goes first, but only when [target] is a folder itself. A
 * junction or symbolic link leads to a folder that is not this one, so its marker is not touched. If the rest of the
 * removal then stops partway, the folder no longer looks complete, so a later publish or launch replaces it rather than
 * reusing a folder that is missing files.
 */
private fun removeStaleTarget(target: Path, completeMarker: String) {
    if (isRealDirectory(target)) Files.deleteIfExists(target.resolve(completeMarker))
    deleteRecursively(target)
}

/**
 * True when [path] is a folder itself. It is read without following links, so a junction (which Windows reports as
 * "other") and a symbolic link are not folders. A missing entry is not a folder either. An error other than "missing"
 * is thrown, as in [isDirectoryChecked].
 */
internal fun isRealDirectory(path: Path): Boolean = try {
    val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    attributes.isDirectory && !attributes.isSymbolicLink && !attributes.isOther
} catch (ignored: NoSuchFileException) {
    false
}

/**
 * [Files.isRegularFile] for a check whose answer decides whether a folder is replaced. [Files.isRegularFile] reads any
 * error as "no", so a file that cannot be inspected would look missing. Here only a missing file counts as no; any
 * other error is thrown.
 */
internal fun isRegularFileChecked(path: Path): Boolean = try {
    Files.readAttributes(path, BasicFileAttributes::class.java).isRegularFile
} catch (ignored: NoSuchFileException) {
    false
}

/** [Files.isDirectory] with the rule of [isRegularFileChecked]: only a missing entry counts as no. */
internal fun isDirectoryChecked(path: Path): Boolean = try {
    Files.readAttributes(path, BasicFileAttributes::class.java).isDirectory
} catch (ignored: NoSuchFileException) {
    false
}

/** A staging folder this old belongs to an install that stopped. A newer one may still be in use. */
private const val STALE_AFTER_MILLIS = 60L * 60 * 1000

/**
 * Deletes the folders in [parent] whose names start with [prefix] and whose last-modified time is more than an
 * hour old. Does nothing if [parent] does not exist. A folder that cannot be removed is skipped, and a later
 * install tries again.
 */
fun deleteStaleStaging(parent: Path, prefix: String) {
    if (!Files.isDirectory(parent)) return
    val cutoff = System.currentTimeMillis() - STALE_AFTER_MILLIS
    Files.newDirectoryStream(parent).use { entries ->
        for (entry in entries) {
            if (!entry.fileName.toString().startsWith(prefix)) continue
            if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue
            try {
                if (Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis() < cutoff) {
                    deleteRecursively(entry)
                }
            } catch (ignored: IOException) {
                // Skipped. A later install tries again.
            }
        }
    }
}

/**
 * Lists [root] and everything under it. A folder is entered only if it really is where its name places it, so a
 * junction or symbolic link is listed but never entered, and nothing outside [root] is listed through it. An entry that
 * disappears during the listing (another launcher window is removing the same folder) is still listed, and deleting it
 * again does nothing. Any other failure is thrown as it happened. A folder that [enter] refuses is listed and not entered.
 * [onLink] is told about each junction and symbolic link.
 */
internal fun listTree(root: Path, enter: (Path) -> Boolean = { true }, onLink: (Path) -> Unit = {}): List<Path> {
    val start = root.toAbsolutePath().normalize()
    val found = ArrayList<Path>()
    // The real location of each folder that has been entered. A child folder must be where its name says, under it.
    val realLocations = HashMap<Path, Path>()
    Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            // add, not +=: a Path is also an Iterable of its names, and += would pick that overload.
            found.add(dir)
            if (!enter(dir)) return FileVisitResult.SKIP_SUBTREE
            val entered = try {
                val real = dir.toRealPath()
                val parentReal = if (dir == start) dir.parent?.toRealPath() else realLocations[dir.parent]
                real.takeIf { parentReal != null && it == parentReal.resolve(dir.fileName) }
            } catch (ignored: NoSuchFileException) {
                // The folder vanished during the walk, or it is a junction whose target is gone. Its link is still listed.
                null
            }
            if (entered == null) {
                onLink(dir)
                return FileVisitResult.SKIP_SUBTREE
            }
            realLocations[dir] = entered
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            found.add(file)
            if (attrs.isSymbolicLink) onLink(file)
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
            // The walker cannot open a junction whose target is gone. The link is still listed, so it can be removed.
            // NoSuchFileException means the entry is already gone. Any other failure is an error.
            if (exc !is NoSuchFileException) throw exc
            found.add(file)
            return FileVisitResult.CONTINUE
        }
    })
    return found
}
