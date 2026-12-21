package dev.lickity.launcher.launch

import dev.lickity.launcher.auth.MicrosoftAuth
import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.install.InstalledGame
import dev.lickity.launcher.mojang.Rules
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Builds the game command line and starts the game.
 *
 * The argument order is: java, memory flags, the user's JVM flags, Mojang's JVM arguments
 * (classpath and natives), the main class, then Mojang's game arguments. Mojang's rules and
 * placeholders are applied by [Rules].
 */
object GameLauncher {
    private const val LAUNCHER_NAME = "lickity"
    private const val LAUNCHER_VERSION = "0.1.0"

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

        val cmd = mutableListOf(javaExe.toAbsolutePath().toString())
        cmd += "-Xms${settings.maxMemoryMb}M"
        cmd += "-Xmx${settings.maxMemoryMb}M"
        cmd += settings.jvmArgs.split(Regex("\\s+")).filter { it.isNotBlank() }
        cmd += Rules.flattenArguments(game.vanilla.arguments?.jvm.orEmpty(), vars)
        cmd += game.fabric.mainClass
        cmd += Rules.flattenArguments(game.vanilla.arguments?.game.orEmpty(), vars)
        return cmd
    }

    /**
     * Starts the game. Output goes to a timestamped log file under AppPaths.logsDir, and each line is
     * also passed to [onLine]. The process runs independently of the launcher window.
     */
    fun start(command: List<String>, gameDir: Path, onLine: (String) -> Unit): Process {
        Files.createDirectories(gameDir)
        Files.createDirectories(AppPaths.logsDir)
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val logFile = AppPaths.logsDir.resolve("game-$stamp.log")

        val process = ProcessBuilder(command)
            .directory(gameDir.toFile())
            .redirectErrorStream(true)
            .start()

        Thread({
            Files.newBufferedWriter(logFile).use { writer ->
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        writer.write(line)
                        writer.newLine()
                        writer.flush()
                        onLine(line)
                    }
                }
            }
        }, "lickity-game-output").apply { isDaemon = true }.start()
        return process
    }
}
