package dev.lickity.launcher.config

import dev.lickity.launcher.io.moveAside
import dev.lickity.launcher.io.writeAtomic
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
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
 * Read from the environment variable LICKITY_AZURE_CLIENT_ID. Developers working from a source checkout can
 * also put it in `local.properties` (key: azure.clientId). That file is read only when the launcher runs from
 * the folder that holds its Gradle build file, so a stray file in some other folder cannot change the sign-in
 * app. The ID is not a secret, but it is kept out of source control.
 */
object AzureConfig {
    fun clientId(): String? {
        System.getenv("LICKITY_AZURE_CLIENT_ID")?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        if (!File("build.gradle.kts").isFile) return null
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
    /**
     * Extra JVM options typed by the user. Null means "use the launcher's defaults", so a better default reaches
     * everyone, including people who opened the settings page before it changed.
     */
    val jvmArgs: String? = null,
    val enableSodium: Boolean = false,
    val enableEntityCulling: Boolean = false,
) {
    /** The JVM options passed to the game, without any that the launcher must control itself. */
    fun jvmOptionTokens(): List<String> =
        (jvmArgs ?: DEFAULT_JVM_ARGS).split(WHITESPACE).filter { it.isNotBlank() && !isLauncherOwned(it) }

    /** Settings with every value inside its safe range, plus a note for each change the player should know about. */
    fun checked(): Checked {
        val notes = mutableListOf<String>()
        val memory = maxMemoryMb.coerceIn(MIN_MEMORY_MB, MAX_MEMORY_MB)
        if (memory != maxMemoryMb) notes += "Memory set to $memory MB (allowed: $MIN_MEMORY_MB to $MAX_MEMORY_MB)."

        var jvm = jvmArgs
        if (jvm == LEGACY_DEFAULT_JVM_ARGS || jvm == DEFAULT_JVM_ARGS) {
            jvm = null
        } else if (jvm != null) {
            val tokens = jvm.split(WHITESPACE).filter { it.isNotBlank() }
            val dropped = tokens.filter { isLauncherOwned(it) }
            if (dropped.isNotEmpty()) notes += "Ignored options the launcher sets itself: ${dropped.joinToString(" ")}."
            jvm = tokens.filterNot { isLauncherOwned(it) }.joinToString(" ")
        }
        return Checked(copy(maxMemoryMb = memory, jvmArgs = jvm), notes)
    }

    data class Checked(val settings: LauncherSettings, val notes: List<String>)

    companion object {
        const val MIN_MEMORY_MB = 2048
        const val MAX_MEMORY_MB = 16384

        /**
         * Matches docs/JVM_FLAGS.md, without the -Xms/-Xmx values, which come from maxMemoryMb. Pre-touching the
         * whole heap (AlwaysPreTouch) is deliberately not included: it makes every start slower.
         */
        const val DEFAULT_JVM_ARGS =
            "-XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -XX:+ParallelRefProcEnabled " +
                "-XX:MaxGCPauseMillis=200 -XX:+DisableExplicitGC " +
                "-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M " +
                "-XX:G1ReservePercent=20 -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 " +
                "-XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 " +
                "-XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 " +
                "-XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1"

        /** The default that earlier launcher builds wrote into settings.json. It is treated as "no override". */
        const val LEGACY_DEFAULT_JVM_ARGS =
            "-XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -XX:+ParallelRefProcEnabled " +
                "-XX:MaxGCPauseMillis=200 -XX:+DisableExplicitGC -XX:+AlwaysPreTouch " +
                "-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M " +
                "-XX:G1ReservePercent=20 -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 " +
                "-XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 " +
                "-XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 " +
                "-XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1"

        private val WHITESPACE = Regex("\\s+")

        /** Options the launcher controls itself: memory, classpath, agents, and the natives path. */
        internal fun isLauncherOwned(token: String): Boolean =
            token.startsWith("-Xmx") || token.startsWith("-Xms") ||
                token == "-cp" || token == "-classpath" || token == "--class-path" || token == "-jar" ||
                token.startsWith("-javaagent:") || token.startsWith("-agentlib:") || token.startsWith("-agentpath:") ||
                token.startsWith("-Djava.class.path") || token.startsWith("-Djava.library.path")
    }
}

object SettingsStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    /** Settings, plus a short note for the player when a value was changed or the file was damaged. */
    data class Loaded(val settings: LauncherSettings, val notice: String?)

    /** Returns the saved settings, or defaults if the file is missing or cannot be used. */
    fun load(file: Path = AppPaths.settingsFile): LauncherSettings = loadWithNotice(file).settings

    fun loadWithNotice(file: Path = AppPaths.settingsFile): Loaded {
        if (!Files.isRegularFile(file)) return Loaded(LauncherSettings(), null)
        val text = try {
            Files.readString(file)
        } catch (ignored: IOException) {
            return Loaded(LauncherSettings(), "Settings could not be read, so defaults are in use.")
        }
        val parsed = try {
            json.decodeFromString(LauncherSettings.serializer(), text)
        } catch (ignored: SerializationException) {
            // Keep the damaged file for inspection. Overwriting it silently would lose the user's settings.
            val aside = moveAside(file)
            val where = aside?.fileName?.toString() ?: "a copy could not be kept"
            return Loaded(LauncherSettings(), "The settings file was damaged, so defaults are in use. Damaged copy: $where.")
        }
        val checked = parsed.checked()
        return Loaded(checked.settings, checked.notes.joinToString(" ").ifEmpty { null })
    }

    /** Writes the settings atomically, so an interrupted save cannot leave an unreadable file behind. */
    fun save(settings: LauncherSettings, file: Path = AppPaths.settingsFile) {
        val text = json.encodeToString(LauncherSettings.serializer(), settings.checked().settings)
        writeAtomic(file, text.toByteArray(StandardCharsets.UTF_8))
    }
}
