package dev.lickity.launcher.launch

import dev.lickity.launcher.auth.MicrosoftAuth
import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.install.InstalledGame
import dev.lickity.launcher.mojang.Rules
import java.io.BufferedReader
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Builds the game command line and starts the game.
 *
 * The argument order is: java, memory flags, the user's JVM flags, Mojang's JVM arguments (classpath and
 * natives), the main class, then Mojang's game arguments. Mojang's rules and placeholders are applied by [Rules].
 */
object GameLauncher {
    private const val LAUNCHER_NAME = "lickity"
    private const val LAUNCHER_VERSION = "0.1.0"

    /** Game logs kept on disk. Older ones are removed when a new game starts. */
    private const val LOGS_TO_KEEP = 20

    fun buildCommand(
        javaExe: Path,
        game: InstalledGame,
        settings: LauncherSettings,
        session: MicrosoftAuth.Session,
    ): List<String> {
        val vars = mapOf(
            "auth_player_name" to session.username,
            "version_name" to game.fabric.id,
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
            "resolution_width" to "854",
            "resolution_height" to "480",
        )

        val memory = settings.maxMemoryMb.coerceIn(LauncherSettings.MIN_MEMORY_MB, LauncherSettings.MAX_MEMORY_MB)
        val cmd = mutableListOf(javaExe.toAbsolutePath().toString())
        cmd += "-Xms${memory}M"
        cmd += "-Xmx${memory}M"
        cmd += settings.jvmOptionTokens()
        cmd += Rules.flattenArguments(game.vanilla.arguments?.jvm.orEmpty(), vars)
        cmd += game.fabric.mainClass
        cmd += Rules.flattenArguments(game.vanilla.arguments?.game.orEmpty(), vars)
        return cmd
    }

    /**
     * Starts the game and returns its process. Output goes to a new log file in AppPaths.logsDir, and each line
     * is also passed to [onLine]. The log is opened before the game starts. Reading continues even if [onLine]
     * or the log fails, so the game can never block on a full output pipe.
     */
    fun start(command: List<String>, gameDir: Path, onLine: (String) -> Unit): Process {
        Files.createDirectories(gameDir)
        Files.createDirectories(AppPaths.logsDir)
        runCatching { pruneOldLogs(AppPaths.logsDir) }

        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        // createTempFile picks a name that does not exist yet, so two launches never share a log file.
        val logFile = Files.createTempFile(AppPaths.logsDir, "game-$stamp-", ".log")
        val log = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8)
        val process = try {
            ProcessBuilder(command).directory(gameDir.toFile()).redirectErrorStream(true).start()
        } catch (e: IOException) {
            log.close()
            Files.deleteIfExists(logFile)
            throw e
        }

        Thread({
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
        }, "lickity-game-output").apply { isDaemon = true }.start()
        return process
    }

    private fun readLineOrNull(reader: BufferedReader): String? = try {
        reader.readLine()
    } catch (ignored: IOException) {
        null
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
}
