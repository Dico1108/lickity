package dev.lickity.launcher.config

import dev.lickity.launcher.io.isRegularFileChecked
import dev.lickity.launcher.io.moveAside
import dev.lickity.launcher.io.writeAtomic
import dev.lickity.launcher.pack.ModLoader
import kotlinx.serialization.SerialName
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
    private val instancesDir: Path = dataDir.resolve("instances")

    /** The imported modpacks, each in its own game folder. */
    val modpacksDir: Path = instancesDir.resolve("modpacks")
    val runtimeDir: Path = dataDir.resolve("runtime")
    val settingsFile: Path = dataDir.resolve("settings.json")
    val logsDir: Path = dataDir.resolve("logs")

    /** The game folder for [loader]: mods, worlds, and options. */
    fun gameDir(loader: ModLoader): Path = instancesDir.resolve(loader.instanceName)
}

/**
 * The Azure application (client) ID for the Microsoft device-code sign-in.
 *
 * The lookup order is: the environment variable LICKITY_AZURE_CLIENT_ID (read at runtime), then the ID compiled in
 * from LICKITY_AZURE_CLIENT_ID at build time (release installers), then `local.properties` (key: azure.clientId).
 * That file is read only when the lickity.dev system property is "true", which `gradlew run` sets. A JVM option in
 * the environment (JDK_JAVA_OPTIONS) can set the same property, but anyone who can set environment variables can
 * already set LICKITY_AZURE_CLIENT_ID, so the file opens no new route. The ID is not a secret, but it is kept out of
 * source control.
 */
object AzureConfig {
    fun clientId(): String? = clientIdFrom(
        env = System.getenv("LICKITY_AZURE_CLIENT_ID"),
        devRun = System.getProperty("lickity.dev") == "true",
        localProperties = File("local.properties"),
        built = BUILT_AZURE_CLIENT_ID,
    )

    /** The lookup rules behind [clientId], with every input passed in so they can be tested. */
    internal fun clientIdFrom(env: String?, devRun: Boolean, localProperties: File, built: String? = null): String? {
        val fromEnv = env?.trim()?.takeIf { it.isNotEmpty() }
        if (fromEnv != null) return fromEnv
        val fromBuild = built?.trim()?.takeIf { it.isNotEmpty() }
        if (fromBuild != null) return fromBuild
        if (!devRun) return null
        if (!localProperties.isFile) return null
        val props = Properties()
        try {
            localProperties.inputStream().use { props.load(it) }
        } catch (ignored: IOException) {
            return null
        } catch (ignored: IllegalArgumentException) {
            // Properties.load rejects a malformed \u escape. A typo in this development file must not stop the launcher.
            return null
        }
        return props.getProperty("azure.clientId")?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * The result of [LauncherSettings.splitOwnedArgs]: the JVM tokens to keep, and the items removed. The value of a removed
 * flag, such as the path after -cp, is shown as "<value>" rather than repeated. An option written as one token, such as
 * -Djava.home=..., is shown whole, because it is the text the player typed.
 */
internal data class OwnedArgs(val kept: List<String>, val dropped: List<String>)

/** How the launcher's window looks. */
@Serializable
enum class Look {
    /** Black, with light gray text and dark purple buttons. */
    @SerialName("simple")
    SIMPLE,

    /** A block landscape for each entry, by night or by day. */
    @SerialName("scenery")
    SCENERY,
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
    /** The mod loader that Play starts. */
    val loader: ModLoader = ModLoader.FABRIC,
    /** The imported modpack that Play starts instead of Lickity's own pack, by its folder name. Null for Lickity's pack. */
    val modpack: String? = null,
    val look: Look = Look.SIMPLE,
    /** Night or day in [Look.SCENERY]. [Look.SIMPLE] is always black. */
    val darkMode: Boolean = true,
) {
    /**
     * The JVM options passed to the game, without any that the launcher must control itself. If nothing is left, for
     * example after a blank field or after only removed options, the launcher's defaults are used, so Play never starts
     * without tuning. [checked] makes the same choice when the settings are saved. The [ENFORCED_JVM_OPTIONS] come first,
     * unless the text already holds them, so the text cannot turn them off.
     */
    fun jvmOptionTokens(): List<String> {
        val kept = splitOwnedArgs(typedOrDefault()).kept.ifEmpty { splitOwnedArgs(DEFAULT_JVM_ARGS).kept }
        return ENFORCED_JVM_OPTIONS.filterNot { it in kept } + kept
    }

    /** The launcher-owned options that [jvmOptionTokens] leaves out, so the launch log can say what was removed. */
    fun removedJvmOptions(): List<String> = splitOwnedArgs(typedOrDefault()).dropped

    /**
     * The text whose options are used. Nothing typed, or the default that earlier builds saved, means the launcher's
     * defaults. [checked] makes the same choice when the settings are saved.
     */
    private fun typedOrDefault(): String = jvmArgs?.takeUnless { it == LEGACY_DEFAULT_JVM_ARGS } ?: DEFAULT_JVM_ARGS

    /** Settings with every value inside its safe range, plus a note for each change the player should know about. */
    fun checked(): Checked {
        val notes = mutableListOf<String>()
        val memory = maxMemoryMb.coerceIn(MIN_MEMORY_MB, MAX_MEMORY_MB)
        if (memory != maxMemoryMb) notes += "Memory set to $memory MB (allowed: $MIN_MEMORY_MB to $MAX_MEMORY_MB)."

        var jvm = jvmArgs
        if (jvm == LEGACY_DEFAULT_JVM_ARGS || jvm == DEFAULT_JVM_ARGS) {
            jvm = null
        } else if (jvm != null && jvm.isBlank()) {
            // An empty field means no options were typed, so the launcher's defaults are used.
            jvm = null
            notes += "No JVM options were typed, so the launcher's default options are used."
        } else if (jvm != null) {
            val owned = splitOwnedArgs(jvm)
            if (owned.dropped.isNotEmpty()) {
                val kept = owned.kept.joinToString(" ")
                notes += "Removed JVM settings the launcher controls, does not allow, or that are not options: " +
                    "${owned.dropped.joinToString(" ")}."
                // Nothing typed is left: use the launcher's defaults, not no tuning at all, and say so.
                if (kept.isEmpty()) notes += "No other options were left, so the launcher's default options are used."
                jvm = kept.ifEmpty { null }
            }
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
                "-XX:+PerfDisableSharedMem -XX:-CreateCoredumpOnCrash -XX:MaxTenuringThreshold=1"

        /** The default that earlier launcher builds wrote into settings.json. It is treated as "no override". */
        const val LEGACY_DEFAULT_JVM_ARGS =
            "-XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -XX:+ParallelRefProcEnabled " +
                "-XX:MaxGCPauseMillis=200 -XX:+DisableExplicitGC -XX:+AlwaysPreTouch " +
                "-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M " +
                "-XX:G1ReservePercent=20 -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 " +
                "-XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 " +
                "-XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 " +
                "-XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1"

        /**
         * Options the launcher adds to every game start, unless the text already holds them. Without -XX:+PerfDisableSharedMem
         * the JVM writes a performance data file while the game runs, and that file holds the command line, so the sign-in
         * token. The flag is also in [DEFAULT_JVM_ARGS]. The text cannot turn it off, because a typed
         * -XX:-PerfDisableSharedMem is removed (see [OWNED_PREFIXES]).
         *
         * -XX:-CreateCoredumpOnCrash turns off the JVM's crash dumps. On Windows the dump is a minidump (hs_err_pid*.mdmp) of
         * the whole process memory, and a probe found the sign-in token in one. The launcher deletes such a dump when it finds
         * one (see GameLauncher.redactCrashReports). The obsolete -XX:+CreateMinidumpOnCrash flag is not set here, because it
         * prints a warning on every start and a future JVM may refuse it, which would stop the game from starting. Its typed
         * form is removed instead (see [OWNED_PREFIXES]).
         */
        val ENFORCED_JVM_OPTIONS: List<String> = listOf(
            "-XX:+PerfDisableSharedMem",
            "-XX:-CreateCoredumpOnCrash",
        )

        private val WHITESPACE = Regex("\\s+")

        /**
         * Flags whose value is the next token. The launcher controls these, so the flag and its value are both dropped,
         * whatever the value looks like, because the JVM would consume it as the value. A module path or patch lets the
         * game load code from a folder the user chose. A source-file or describe flag would replace the game's main class.
         */
        private val VALUE_FLAGS = setOf(
            "-cp", "-classpath", "--class-path", "-jar",
            "-p", "--module-path", "--upgrade-module-path", "--patch-module", "--add-modules", "-m", "--module",
            "--source", "-d", "--describe-module",
        )

        /**
         * Flags whose value is the next token, and which the launcher keeps: module exports, opens, reads, and limits.
         * The value is kept only when it is a plain word (see [isPlainValue]), so a flag cannot carry an option past
         * the checks above.
         */
        private val VALUE_KEPT_FLAGS = setOf("--add-exports", "--add-opens", "--add-reads", "--limit-modules")

        /** Unified-logging tags whose selectors match the JVM's command-line record (see [logsCommandLine]). */
        private val LOG_COMMAND_LINE_TAGS = setOf("all", "arguments")

        /**
         * Prefixes of options the launcher does not pass through. They cover memory and boot options, agents, the class
         * and module paths, native library folders, argument files, and options that run commands or read flags from a
         * file on a crash. They also cover options that load extra mods or code (every Fabric and NeoForge loader setting, and
         * the class path settings of NeoForge's start-up library), change the trust store,
         * the Java home, or the security settings, or load code by name or from a URL: RMI codebases, JNDI and log4j
         * lookups, shared class archives, and the JDK's boot and module paths.
         *
         * Two more groups keep the sign-in token off disk and out of the game's output. The first writes the command line
         * or the token from memory somewhere the launcher does not read: heap dumps, the JVM error file (also when it goes
         * to stdout or stderr), perf data, the VM log, compilation logs, printed settings (-XshowSettings), flight
         * recordings, crash dumps (-XX:+CreateCoredumpOnCrash, and the obsolete -XX:+CreateMinidumpOnCrash, which write the
         * whole process memory), the HTTP request capture (-Dsun.net.http.captureRules, which writes the bytes of plain HTTP
         * requests to a file), TLS and HTTP client debug output, and the JDK's logging configuration (-Djava.util.logging.* and
         * -Djdk.system.logger.*), whose file or level can turn on a request-header logger. The second is the Mojang service hosts, which would send the token
         * to a server the user names. Remote management (JMX) is included too, because it would open a port that
         * accepts commands from the network. JVMCI, the JVM's compiler interface, is removed too (see [isLauncherOwned]): with
         * native-library mode on, JVMCILibPath makes the JVM load a native library from a folder the user chose. The launcher
         * always sets -XX:+PerfDisableSharedMem (see [ENFORCED_JVM_OPTIONS]), so -XX:-PerfDisableSharedMem is removed.
         */
        private val OWNED_PREFIXES = listOf(
            "-Xmx", "-Xms", "-Xbootclasspath", "-Xrun", "-XX:MaxHeapSize", "-XX:InitialHeapSize",
            "-javaagent:", "-agentlib:", "-agentpath:", "-Djava.class.path", "-Djava.library.path", "--class-path=",
            "--module-path=", "--upgrade-module-path=", "--patch-module=", "--add-modules=", "--module=",
            "--describe-module=", "--source=",
            "-Djdk.boot.", "-Djdk.module.", "-Djdk.vm.ci.", "-Djdk.internal.vm.ci.",
            "-XX:OnError", "-XX:OnOutOfMemoryError", "-XX:VMOptionsFile", "-XX:Flags=", "-XX:SharedArchiveFile",
            "-XX:HeapDump", "-XX:+HeapDump", "-XX:ErrorFile", "-XX:+ErrorFileTo",
            "-XX:+PerfDataSaveToFile", "-XX:PerfDataSaveFile", "-XX:+LogVMOutput", "-XX:LogFile",
            "-XX:-PerfDisableSharedMem", "-XX:+CreateCoredumpOnCrash", "-XX:+CreateMinidumpOnCrash",
            "-XX:+LogCompilation", "-XshowSettings",
            "-XX:StartFlightRecording", "-XX:FlightRecorderOptions",
            "-Djavax.net.debug", "-Djdk.httpclient.", "-Djdk.internal.httpclient.", "-Dsun.net.http.capture",
            "-Djava.util.logging.", "-Djdk.system.logger.",
            "-Dorg.lwjgl.", "-Dfabric.",
            "-Dfml.", "-Dbsl.", "-DlegacyClassPath", "-DignoreList", "-DmergeModules", "-DlibraryDirectory",
            "-Djavax.net.ssl.trustStore", "-Djava.security.properties", "-Djava.home",
            "-Djava.system.class.loader", "-Dsun.boot.", "-Djna.", "-Djava.rmi.", "-Dcom.sun.jndi.", "-Dlog4j",
            "-Dminecraft.api.", "-Dcom.sun.management.",
        )

        /**
         * True for a token the launcher does not pass to the game: see [VALUE_FLAGS], [OWNED_PREFIXES], [logsCommandLine],
         * and "@file". A token that names JVMCI, the JVM's compiler interface, is dropped too. A token with a double quote is dropped too. The prefix checks see the token as typed, but the Java
         * launcher on Windows removes the quote characters before the JVM reads it, so -"javaagent:x.jar" would load an
         * agent while passing the check. Any token with a double quote is therefore dropped.
         */
        internal fun isLauncherOwned(token: String): Boolean =
            token in VALUE_FLAGS || token.startsWith("@") || token.contains('"') ||
                token.contains("jvmci", ignoreCase = true) || logsCommandLine(token) ||
                OWNED_PREFIXES.any { token.startsWith(it) }

        /**
         * True for a unified-logging option (-Xlog) that would record the command line. The JVM prints java_command under
         * the arguments tag at info level, so a selector that matches it at info or a lower level (for example all=info or
         * arguments) records the sign-in token in the log file or the game's output. Other -Xlog options, such as -Xlog:gc,
         * are kept. The JVM accepts tag and level names in any case (-Xlog:all=INFO and -Xlog:Arguments=info both record
         * the command line), so both are compared in lower case.
         */
        internal fun logsCommandLine(token: String): Boolean {
            if (!token.startsWith("-Xlog:")) return false
            return token.removePrefix("-Xlog:").substringBefore(':').split(',').any { selector ->
                val tag = selector.substringBefore('=').removeSuffix("*").lowercase()
                val level = (if ('=' in selector) selector.substringAfter('=') else "info").lowercase()
                tag in LOG_COMMAND_LINE_TAGS && level in setOf("trace", "debug", "info")
            }
        }

        /** A value the launcher can keep: a plain word that is not an option and is not owned by the launcher. */
        private fun isPlainValue(token: String): Boolean = !token.startsWith("-") && !isLauncherOwned(token)

        /**
         * Splits user JVM options into the tokens to keep and the items to drop. A flag that takes its value as the next
         * token drops that value too, so "-cp mods.jar" cannot leave "mods.jar" behind to be read as the main class. A
         * word that is not an option is dropped as well: the JVM would read it as the main class, which stops the launch.
         */
        internal fun splitOwnedArgs(raw: String): OwnedArgs {
            val tokens = raw.split(WHITESPACE).filter { it.isNotBlank() }
            val kept = mutableListOf<String>()
            val dropped = mutableListOf<String>()
            var i = 0
            while (i < tokens.size) {
                val token = tokens[i++]
                val next = tokens.getOrNull(i)
                when {
                    token in VALUE_FLAGS -> if (next != null) {
                        dropped += "$token <value>"
                        i++
                    } else {
                        dropped += token
                    }
                    token in VALUE_KEPT_FLAGS && next != null && isPlainValue(next) -> {
                        kept += token
                        kept += next
                        i++
                    }
                    token in VALUE_KEPT_FLAGS -> dropped += token
                    isLauncherOwned(token) -> dropped += token
                    token.startsWith("-") -> kept += token
                    else -> dropped += token
                }
            }
            return OwnedArgs(kept, dropped)
        }
    }
}

object SettingsStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    /** Settings, plus a short note for the player when a value was changed or the file was damaged. */
    data class Loaded(
        val settings: LauncherSettings,
        val notice: String?,
        /** The file exists but could not be read, so [settings] are defaults and not what the player saved. */
        val unreadable: Boolean = false,
    )

    private const val UNREADABLE_NOTICE = "Settings could not be read, so defaults are in use."

    /** Returns the saved settings, or defaults if the file is missing or cannot be used. */
    fun load(file: Path = AppPaths.settingsFile): LauncherSettings = loadWithNotice(file).settings

    fun loadWithNotice(file: Path = AppPaths.settingsFile): Loaded {
        // A file that cannot be inspected gets the same notice as one that cannot be read. Treating it as missing would
        // hide the problem from the player.
        val present = try {
            isRegularFileChecked(file)
        } catch (ignored: IOException) {
            return Loaded(LauncherSettings(), UNREADABLE_NOTICE, unreadable = true)
        }
        if (!present) return Loaded(LauncherSettings(), null)
        val text = try {
            Files.readString(file)
        } catch (ignored: IOException) {
            return Loaded(LauncherSettings(), UNREADABLE_NOTICE, unreadable = true)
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

    /**
     * Saves only what Play starts, the mod loader and the imported [modpack], and keeps every other saved setting. Throws an IOException if the file cannot be read,
     * because writing it then would replace the player's settings with defaults.
     */
    fun saveLoader(loader: ModLoader, file: Path = AppPaths.settingsFile, modpack: String? = null) =
        change(file) { it.copy(loader = loader, modpack = modpack) }

    /** Saves only how the window looks, in the same way as [saveLoader]. */
    fun saveLook(look: Look, darkMode: Boolean, file: Path = AppPaths.settingsFile) =
        change(file) { it.copy(look = look, darkMode = darkMode) }

    private fun change(file: Path, transform: (LauncherSettings) -> LauncherSettings) {
        val saved = loadWithNotice(file)
        if (saved.unreadable) throw IOException("The settings file could not be read, so it was not changed")
        save(transform(saved.settings), file)
    }

    /** Writes the settings atomically, so an interrupted save cannot leave an unreadable file behind. */
    fun save(settings: LauncherSettings, file: Path = AppPaths.settingsFile) {
        val text = json.encodeToString(LauncherSettings.serializer(), settings.checked().settings)
        // Saving replaces the file. A file that cannot be inspected may hold settings the player kept, so the save stops
        // here, and the caller reports it. A missing file is fine.
        isRegularFileChecked(file)
        writeAtomic(file, text.toByteArray(StandardCharsets.UTF_8))
    }
}
