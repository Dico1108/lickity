package dev.lickity.launcher.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.Properties

/** Where Lickity keeps its files. */
object AppPaths {
    private val isWindows = System.getProperty("os.name").lowercase(Locale.ROOT).contains("win")

    /** %APPDATA%\Lickity on Windows, ~/Library/Application Support/Lickity on macOS, ~/.lickity on Linux. */
    val dataDir: Path = when {
        isWindows && System.getenv("APPDATA") != null -> Path.of(System.getenv("APPDATA"), "Lickity")
        System.getProperty("os.name").lowercase(Locale.ROOT).contains("mac") ->
            Path.of(System.getProperty("user.home"), "Library", "Application Support", "Lickity")
        else -> Path.of(System.getProperty("user.home"), ".lickity")
    }

    /** Shared Mojang content: client jar, libraries, assets, natives. */
    val minecraftDir: Path = dataDir.resolve("minecraft")
    val gameDir: Path = dataDir.resolve("instances").resolve("1.21.1")
    val runtimeDir: Path = dataDir.resolve("runtime")
    val settingsFile: Path = dataDir.resolve("settings.json")
    val logsDir: Path = dataDir.resolve("logs")
}

/**
 * The Azure application (client) ID for the Microsoft device-code sign-in.
 *
 * Read from the environment variable LICKITY_AZURE_CLIENT_ID, or from a `local.properties`
 * file in the launcher's working directory (key: azure.clientId). That file is gitignored.
 * The ID is never stored in source control.
 */
object AzureConfig {
    fun clientId(): String? {
        System.getenv("LICKITY_AZURE_CLIENT_ID")?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        val file = File("local.properties")
        if (!file.isFile) return null
        val props = Properties()
        file.inputStream().use { props.load(it) }
        return props.getProperty("azure.clientId")?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/** User settings. Contains no secrets, so it is stored as plain JSON. */
@Serializable
data class LauncherSettings(
    val maxMemoryMb: Int = 6144,
    val jvmArgs: String = DEFAULT_JVM_ARGS,
    val enableSodium: Boolean = false,
    val enableEntityCulling: Boolean = false,
) {
    companion object {
        /** Matches docs/JVM_FLAGS.md, without the -Xms/-Xmx values, which come from maxMemoryMb. */
        const val DEFAULT_JVM_ARGS =
            "-XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -XX:+ParallelRefProcEnabled " +
                "-XX:MaxGCPauseMillis=200 -XX:+DisableExplicitGC -XX:+AlwaysPreTouch " +
                "-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M " +
                "-XX:G1ReservePercent=20 -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 " +
                "-XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 " +
                "-XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 " +
                "-XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1"
    }
}

object SettingsStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    /** Returns defaults if the file is missing or unreadable. */
    fun load(file: Path = AppPaths.settingsFile): LauncherSettings = try {
        if (Files.isRegularFile(file)) {
            json.decodeFromString(LauncherSettings.serializer(), Files.readString(file))
        } else {
            LauncherSettings()
        }
    } catch (e: Exception) {
        LauncherSettings()
    }

    fun save(settings: LauncherSettings, file: Path = AppPaths.settingsFile) {
        Files.createDirectories(file.parent)
        Files.writeString(file, json.encodeToString(LauncherSettings.serializer(), settings))
    }
}
