package dev.lickity.launcher.launch

import dev.lickity.launcher.auth.MicrosoftAuth
import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.install.InstalledGame
import dev.lickity.launcher.io.isRegularFileChecked
import dev.lickity.launcher.io.writeAtomic
import dev.lickity.launcher.modpack.CurseForgeApi
import dev.lickity.launcher.mojang.Rules
import java.io.BufferedReader
import java.io.IOException
import java.io.UncheckedIOException
import java.lang.ProcessHandle
import java.nio.charset.MalformedInputException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Builds the game command line and starts the game.
 *
 * The argument order is: java, memory flags, the user's JVM flags, Mojang's JVM arguments (classpath and
 * natives), the loader's JVM arguments, the loader's main class, then Mojang's and the loader's game arguments.
 * Mojang's rules and placeholders are applied by [Rules].
 */
object GameLauncher {
    private const val LAUNCHER_NAME = "lickity"
    private const val LAUNCHER_VERSION = "0.1.0"

    /** Game logs kept on disk. Older ones are removed when a new game starts. */
    private const val LOGS_TO_KEEP = 20

    /**
     * Written to the game folder while the game runs. Another launcher window reads it before starting a second copy,
     * because the launcher's own check only sees the games it started itself.
     */
    private const val LOCK_FILE_NAME = ".lickity-running"

    /** Reads of the lock are tried this many times in all, with a growing pause, because a virus scanner can hold it briefly. */
    private const val LOCK_READ_ATTEMPTS = 3
    private const val LOCK_READ_RETRY_MS = 100L

    /** A recorded start time further than this from the process's real start time means the process id was reused. */
    private const val START_TIME_TOLERANCE_MS = 2000L

    /** How long a game that must be stopped at start-up is waited for, so the claim is not released while it still runs. */
    private const val STOP_WAIT_SECONDS = 10L

    /**
     * Crash reports and replay logs that the JVM writes into the game folder. A replay log for a single compile has the
     * compile id after the process id, as in replay_pid*_compid*.log.
     */
    private val CRASH_REPORT_NAME = Regex("""^(hs_err_pid|replay_pid)\d+(_compid\d+)?\.log$""")

    /** A crash minidump of the whole process memory, as in hs_err_pid*.mdmp. It cannot be redacted, so it is deleted. */
    private val CRASH_DUMP_NAME = Regex("""^hs_err_pid\d+\.mdmp$""")

    /** A report is read whole to clean it. One larger than this is deleted, like a minidump, so it cannot fill the memory. */
    private const val MAX_REPORT_BYTES = 64L * 1024 * 1024

    /** The access token as it follows `--accessToken` in the command line that a crash report prints. */
    private val ACCESS_TOKEN_ARG = Regex("""(--accessToken\s+)\S+""")

    fun buildCommand(
        javaExe: Path,
        game: InstalledGame,
        settings: LauncherSettings,
        session: MicrosoftAuth.Session,
    ): List<String> {
        val vars = mapOf(
            "auth_player_name" to session.username,
            "version_name" to game.loader.id,
            "game_directory" to game.gameDir.toAbsolutePath().toString(),
            "assets_root" to game.assetsDir.toAbsolutePath().toString(),
            "assets_index_name" to game.vanilla.assetIndex.id,
            // Launchers pass the UUID without dashes.
            "auth_uuid" to session.uuid.replace("-", ""),
            "auth_access_token" to session.accessToken,
            "auth_session" to session.accessToken,
            "clientid" to "",
            "auth_xuid" to "",
            "user_type" to "msa",
            "version_type" to "release",
            "user_properties" to "{}",
            "natives_directory" to game.natives.toAbsolutePath().toString(),
            "launcher_name" to LAUNCHER_NAME,
            "launcher_version" to LAUNCHER_VERSION,
            "classpath" to game.classpath.joinToString(java.io.File.pathSeparator) { it.toAbsolutePath().toString() },
            "classpath_separator" to java.io.File.pathSeparator,
            "library_directory" to game.librariesDir.toAbsolutePath().toString(),
            "resolution_width" to "854",
            "resolution_height" to "480",
        )

        val memory = settings.maxMemoryMb.coerceIn(LauncherSettings.MIN_MEMORY_MB, LauncherSettings.MAX_MEMORY_MB)
        val cmd = mutableListOf(javaExe.toAbsolutePath().toString())
        cmd += "-Xms${memory}M"
        cmd += "-Xmx${memory}M"
        cmd += settings.jvmOptionTokens()
        cmd += Rules.flattenArguments(game.vanilla.arguments?.jvm.orEmpty(), vars)
        cmd += Rules.flattenArguments(game.loader.arguments.jvm, vars)
        cmd += game.loader.mainClass
        cmd += Rules.flattenArguments(game.vanilla.arguments?.game.orEmpty(), vars)
        cmd += Rules.flattenArguments(game.loader.arguments.game, vars)
        return cmd
    }

    /**
     * Starts the game and returns its process. Output goes to a new log file in AppPaths.logsDir, and each line
     * is also passed to [onLine]. The log is opened before the game starts. Reading continues even if [onLine]
     * or the log fails, so the game can never block on a full output pipe.
     *
     * While the game runs, a lock file in [gameDir] marks it as running (see [isGameRunning]). The game also keeps
     * [claim]: when it exits, the lock is removed and the claim is released. If this function throws, the caller
     * releases [claim].
     */
    internal fun start(command: List<String>, gameDir: Path, claim: LaunchClaim, onLine: (String) -> Unit): Process {
        Files.createDirectories(gameDir)
        Files.createDirectories(AppPaths.logsDir)
        runCatching { pruneOldLogs(AppPaths.logsDir) }

        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        // createTempFile picks a name that does not exist yet, so two launches never share a log file.
        val logFile = Files.createTempFile(AppPaths.logsDir, "game-$stamp-", ".log")
        val log = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8)
        val process = try {
            val builder = ProcessBuilder(command).directory(gameDir.toFile()).redirectErrorStream(true)
            // Mods can read the environment, and the player's CurseForge key is only for CurseForge.
            CurseForgeApi.removeKeyFrom(builder.environment())
            builder.start()
        } catch (e: IOException) {
            log.close()
            Files.deleteIfExists(logFile)
            throw e
        }

        // The lock is written before the exit handler is attached, so a game that has already exited still has its
        // lock removed. A lock that cannot be written is reported. The claim is kept anyway, so this window keeps other
        // windows out for as long as it stays open.
        val lockFile = gameDir.resolve(LOCK_FILE_NAME)
        val startMillis = process.toHandle().info().startInstant().map { it.toEpochMilli() }.orElse(0L)
        val lockText = "${process.pid()}\n$startMillis\n"
        try {
            writeAtomic(lockFile, lockText.toByteArray(StandardCharsets.UTF_8))
        } catch (ignored: IOException) {
            onLine(
                "Lickity could not write its lock file, so other Lickity windows cannot see that Minecraft is running. " +
                    "Keep this window open while Minecraft runs.",
            )
        }
        process.onExit().thenRun {
            // Only this game's lock is removed. If another window has started a game since, its lock is kept.
            removeLockIfUnchanged(lockFile, lockText)
            // The claim is released last. Until then no other window can start a game in this folder, so the crash
            // reports are not rewritten while a new game may be writing its own.
            try {
                redactCrashReports(gameDir)
            } finally {
                claim.release()
            }
        }

        val outputThread = Thread({
            log.use { writer ->
                val reader = process.inputStream.bufferedReader(StandardCharsets.UTF_8)
                while (true) {
                    val line = readLineOrNull(reader) ?: break
                    try {
                        writer.write(line)
                        writer.newLine()
                        writer.flush()
                    } catch (ignored: IOException) {
                        // A full disk must not stop the game's output from being read.
                    }
                    try {
                        onLine(line)
                    } catch (ignored: Exception) {
                        // A display error must not stop the reader either.
                    }
                }
            }
        }, "lickity-game-output").apply { isDaemon = true }
        try {
            outputThread.start()
        } catch (e: Throwable) {
            // Without a reader the game would block once its output pipe fills, so it is stopped. The wait lets it exit
            // before the caller releases the claim, so no other window starts a game while this one still runs.
            log.close()
            process.destroyForcibly()
            try {
                process.waitFor(STOP_WAIT_SECONDS, TimeUnit.SECONDS)
            } catch (ignored: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            throw e
        }
        return process
    }

    /**
     * True while a game started from [gameDir] is still running, including one started by another launcher window.
     * This check only reads. A lock left by a game that has exited is ignored, and the next start replaces it. Removing
     * it here could delete the lock of a game that another window is starting at that moment.
     *
     * A lock that exists but stays unreadable counts as running. It may belong to a game that is still open, and a
     * second copy started in the same folder could replace files that game has open. A lock whose text is not valid
     * UTF-8 cannot have been written by this launcher, so it is ignored.
     */
    fun isGameRunning(gameDir: Path, readLock: (Path) -> String = ::readLockText): Boolean {
        val lock = gameDir.resolve(LOCK_FILE_NAME)
        // A lock that cannot be inspected counts as running, as the doc comment says. Files.isRegularFile would read that
        // error as "no lock", so a game that still has its folder open could be treated as gone.
        val isLock = try {
            isRegularFileChecked(lock)
        } catch (ignored: IOException) {
            return true
        }
        if (!isLock) return false
        val text = try {
            readLock(lock)
        } catch (ignored: NoSuchFileException) {
            // The game exited and removed its lock after the check above.
            return false
        } catch (ignored: MalformedInputException) {
            return false
        } catch (ignored: IOException) {
            return true
        }
        val lines = text.lines()
        val pid = lines.getOrNull(0)?.trim()?.toLongOrNull()?.takeIf { it > 0 }
        val handle = pid?.let { ProcessHandle.of(it).orElse(null) }
        if (handle == null || !handle.isAlive) return false
        // A start time of 0 means it was unknown when the game started, so the process id cannot be checked for reuse.
        val recordedStart = lines.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
        val actualStart = handle.info().startInstant().orElse(null)
        if (recordedStart != 0L && actualStart != null &&
            abs(actualStart.toEpochMilli() - recordedStart) > START_TIME_TOLERANCE_MS
        ) {
            // The process id now belongs to another program, so the game that wrote this lock has exited.
            return false
        }
        return true
    }

    /**
     * Removes access tokens from the crash reports and replay logs directly inside [gameDir], and deletes the crash
     * minidumps there, because a minidump holds the whole process memory and cannot be redacted. A report over
     * [MAX_REPORT_BYTES] is deleted too, because it is too large to clean. Subfolders and other
     * files are left alone. A file that cannot be read, written, or deleted is skipped.
     */
    fun redactCrashReports(gameDir: Path) {
        if (!Files.isDirectory(gameDir)) return
        val files = try {
            Files.list(gameDir).use { stream -> stream.filter { Files.isRegularFile(it) }.toList() }
        } catch (ignored: IOException) {
            return
        } catch (ignored: UncheckedIOException) {
            return
        }
        for (file in files) {
            val name = file.fileName.toString()
            if (CRASH_DUMP_NAME.matches(name)) {
                // One dump that cannot be deleted must not stop the others from being removed.
                runCatching { Files.deleteIfExists(file) }
                continue
            }
            if (!CRASH_REPORT_NAME.matches(name)) continue
            try {
                if (Files.size(file) > MAX_REPORT_BYTES) {
                    Files.deleteIfExists(file)
                    continue
                }
                // ISO-8859-1 maps every byte to one char, so the bytes around the token are written back unchanged.
                val original = String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1)
                val redacted = redactAccessTokens(original)
                if (redacted != original) writeAtomic(file, redacted.toByteArray(StandardCharsets.ISO_8859_1))
            } catch (ignored: IOException) {
                // One unreadable report must not stop the others from being cleaned.
            }
        }
    }

    /** Replaces the value after each `--accessToken` in [text] with `<redacted>`. Text without the flag is unchanged. */
    internal fun redactAccessTokens(text: String): String =
        ACCESS_TOKEN_ARG.replace(text) { match -> match.groupValues[1] + "<redacted>" }

    private fun readLineOrNull(reader: BufferedReader): String? = try {
        reader.readLine()
    } catch (ignored: IOException) {
        null
    }

    /**
     * Reads the lock. A plain I/O failure is tried again after a pause, because a virus scanner can hold a new file open
     * for a moment. A missing file and text that is not UTF-8 are not retried, since waiting cannot change them.
     */
    private fun readLockText(lock: Path): String {
        for (attempt in 1 until LOCK_READ_ATTEMPTS) {
            try {
                return Files.readString(lock, StandardCharsets.UTF_8)
            } catch (e: NoSuchFileException) {
                throw e
            } catch (e: MalformedInputException) {
                throw e
            } catch (e: IOException) {
                Thread.sleep(LOCK_READ_RETRY_MS * attempt)
            }
        }
        return Files.readString(lock, StandardCharsets.UTF_8)
    }

    private fun pruneOldLogs(dir: Path) {
        val logs = Files.list(dir).use { stream ->
            stream.filter { p ->
                val name = p.fileName.toString()
                name.startsWith("game-") && name.endsWith(".log")
            }.toList()
        }
        logs.sortedByDescending { Files.getLastModifiedTime(it).toMillis() }
            .drop(LOGS_TO_KEEP)
            .forEach { runCatching { Files.deleteIfExists(it) } }
    }

    /**
     * Deletes the lock only while it still holds [expected], the text this launcher wrote or read. A lock that another
     * launcher window wrote since then is kept. A failure is ignored, because the next start replaces a stale lock.
     */
    internal fun removeLockIfUnchanged(lock: Path, expected: String) {
        runCatching {
            if (Files.readString(lock, StandardCharsets.UTF_8) == expected) Files.deleteIfExists(lock)
        }
    }
}
