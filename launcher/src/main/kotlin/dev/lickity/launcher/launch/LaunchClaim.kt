package dev.lickity.launcher.launch

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/**
 * The right to prepare, start, or change the mods of one game folder. Only one launcher window holds it at a time.
 *
 * The claim is an operating-system file lock on `.lickity-claim` in the game folder. A window takes it before it checks
 * whether a game is running, and keeps it through the install and the start. When a game starts, the claim passes to
 * the game and is released when the game exits (see [GameLauncher.start]). The operating system also drops the lock when
 * the window's process ends, so a crashed window cannot block later launches. Without this claim, two windows could
 * both see "no game running" and both prepare the same folder.
 *
 * The launcher also takes a claim on its data folder while it installs, because the files there are shared by the game
 * folders of both mod loaders.
 */
internal class LaunchClaim private constructor(
    private val key: String,
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {
    /** Releases the claim. Calling it again does nothing. */
    @Synchronized
    fun release() {
        if (!channel.isOpen) return
        runCatching { lock.release() }
        runCatching { channel.close() }
        heldInThisProcess.remove(key)
    }

    override fun close() = release()

    companion object {
        private const val FILE_NAME = ".lickity-claim"

        /** Antivirus scanners can hold a new file open for a moment. The open is retried this many times, this far apart. */
        private const val OPEN_ATTEMPTS = 5
        private const val OPEN_RETRY_MS = 100L

        /**
         * Folders whose claim this process holds. A second channel on the same file in one process can give a
         * misleading result, so a second claim in the same process is refused before the file is touched.
         */
        private val heldInThisProcess = ConcurrentHashMap.newKeySet<String>()

        /**
         * Takes the claim for [gameDir], or returns null if another window holds it. Throws an IOException only when the
         * claim file cannot be opened, for example because the folder cannot be written.
         */
        fun tryAcquire(gameDir: Path): LaunchClaim? {
            val key = gameDir.toAbsolutePath().normalize().toString()
            if (!heldInThisProcess.add(key)) return null
            var acquired = false
            try {
                Files.createDirectories(gameDir)
                val channel = openClaimFile(gameDir.resolve(FILE_NAME))
                val lock = try {
                    channel.tryLock()
                } catch (e: OverlappingFileLockException) {
                    // The same file is already locked in this process by a channel that is not in heldInThisProcess.
                    channel.close()
                    return null
                } catch (e: IOException) {
                    channel.close()
                    throw e
                }
                if (lock == null) {
                    channel.close()
                    return null
                }
                acquired = true
                return LaunchClaim(key, channel, lock)
            } finally {
                if (!acquired) heldInThisProcess.remove(key)
            }
        }

        /**
         * Opens the claim file, retrying a failed open a few times. A failure here is a sharing violation from a scanner or
         * a folder that is not writable yet. Another window never causes it, because the lock is taken after the open.
         */
        private fun openClaimFile(file: Path): FileChannel {
            for (attempt in 1 until OPEN_ATTEMPTS) {
                try {
                    return FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
                } catch (e: FileSystemException) {
                    Thread.sleep(OPEN_RETRY_MS)
                }
            }
            // The last attempt is not caught, so its error is the one reported.
            return FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        }
    }
}
