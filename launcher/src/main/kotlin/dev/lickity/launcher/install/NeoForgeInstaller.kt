package dev.lickity.launcher.install

import dev.lickity.launcher.io.deleteRecursively
import dev.lickity.launcher.io.deleteStaleStaging
import dev.lickity.launcher.io.moveWithRetry
import dev.lickity.launcher.io.syncTree
import dev.lickity.launcher.modpack.CurseForgeApi
import dev.lickity.launcher.mojang.Library
import dev.lickity.launcher.mojang.NeoForgeInstallProfile
import dev.lickity.launcher.mojang.NeoForgeVersion
import dev.lickity.launcher.mojang.VersionJson
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Hashing
import dev.lickity.launcher.net.Http
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile
import java.util.zip.ZipFile

/** The hashes pinned for one NeoForge version. */
internal class NeoForgePins(
    /** SHA-256 of the installer jar on maven.neoforged.net. */
    val installerSha256: String,
    /** The [NeoForgeInstaller.contentDigest] of each jar the steps build and the game needs, by its name in the profile. */
    val builtJars: Map<String, String>,
)

/**
 * Installs NeoForge by running the steps of its own installer.
 *
 * NeoForge does not publish a ready-made game jar, because Minecraft may not be redistributed. Its installer builds one
 * on the player's computer from the Minecraft client that Mojang serves. This class reads the steps from the installer
 * and runs them itself, so that every input is verified first:
 *   - the installer jar, which holds the steps and the patches: a pinned SHA-256
 *   - the libraries and tools: the SHA-1 listed inside the installer
 *   - Mojang's client jar and name mappings: the SHA-1 from Mojang's version metadata
 * The jars that come out are checked against pinned digests as well (see [contentDigest]).
 */
internal class NeoForgeInstaller(
    private val version: String,
    private val minecraftVersion: String,
    private val librariesDir: Path,
    private val cache: VerifiedFiles,
    private val log: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val pins = PINS[version] ?: throw IOException("NeoForge $version has no pinned hashes; refusing to install it")
    private val installerPath = GameInstaller.mavenPath("$COORDINATES:$version:installer")
    private val installerJar = libraryFile(installerPath)

    /** What the installer says about this version. */
    class Metadata(val version: NeoForgeVersion, val profile: NeoForgeInstallProfile)

    /** Fetches the pinned installer if needed, and reads its two metadata files. */
    fun loadMetadata(): Metadata {
        log("Checking NeoForge $version")
        cache.fetchVerified("$MAVEN/$installerPath", installerJar, ExpectedHash(HashAlgo.SHA256, pins.installerSha256))
        val metadata = ZipFile(installerJar.toFile()).use { zip ->
            Metadata(
                version = readJson(zip, "version.json", NeoForgeVersion.serializer()),
                profile = readJson(zip, "install_profile.json", NeoForgeInstallProfile.serializer()),
            )
        }
        if (metadata.version.inheritsFrom != minecraftVersion || metadata.profile.minecraft != minecraftVersion) {
            throw IOException("NeoForge $version is not for Minecraft $minecraftVersion")
        }
        return metadata
    }

    /** The files the game itself needs: the version's libraries, and NeoForge's own jar. */
    fun runtimeTasks(metadata: Metadata): List<FileTask> {
        val universal = "$COORDINATES:$version:universal"
        val own = metadata.profile.libraries.firstOrNull { it.name == universal }
            ?: throw IOException("The NeoForge installer does not list $universal")
        return (metadata.version.libraries + own).map(::fetchTask)
    }

    /**
     * Builds the patched game jars, unless they are already in place. [clientJar] must be verified already. [javaExe]
     * runs the steps. They work in a private folder, and only checked jars are moved into the libraries folder.
     */
    fun buildGame(metadata: Metadata, vanilla: VersionJson, clientJar: Path, javaExe: Path) {
        val profile = metadata.profile
        // Before the early return below, or a folder left by an interrupted build would stay once a later build succeeded.
        deleteStaleStaging(librariesDir, STAGING_PREFIX)
        val built = pins.builtJars.mapValues { (key, _) -> mavenPath(bracketed(profile, key)) }
        if (built.all { (key, path) -> isBuilt(libraryFile(path), pins.builtJars.getValue(key)) }) return

        log("Preparing NeoForge. This takes about a minute and is needed only once.")
        Downloads.fetchAll(profile.libraries.map(::fetchTask), cache, log)

        Files.createDirectories(librariesDir)
        val staging = Files.createTempDirectory(librariesDir, STAGING_PREFIX)
        try {
            runSteps(profile, vanilla, clientJar, javaExe, staging)
            val unexpected = built.mapValues { (_, path) -> contentDigest(staging.resolve(path)) }
                .filter { (key, digest) -> digest != pins.builtJars.getValue(key) }
            if (unexpected.isNotEmpty()) {
                throw IOException("NeoForge setup did not produce the expected files. Got: $unexpected")
            }
            // The jars are flushed before they are moved, so a power cut cannot leave an empty file under the real name.
            syncTree(staging)
            for (path in built.values) {
                val target = libraryFile(path)
                Files.createDirectories(target.parent)
                moveWithRetry(
                    staging.resolve(path),
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                recordBuilt(target)
            }
            cache.save()
        } finally {
            // A leftover staging folder is removed by a later start, so a failed removal cannot hide the real error.
            runCatching { deleteRecursively(staging) }
        }
    }

    /**
     * True if [jar] holds the pinned contents. The cache vouches for a jar that was checked before and has not changed.
     * Without that record, for example after the cache file was deleted, the contents are read again.
     */
    private fun isBuilt(jar: Path, expectedContent: String): Boolean {
        if (cache.lastVerified(jar) != null) return true
        if (!Files.isRegularFile(jar)) return false
        val matches = try {
            contentDigest(jar) == expectedContent
        } catch (ignored: IOException) {
            false
        }
        if (matches) recordBuilt(jar)
        return matches
    }

    private fun recordBuilt(jar: Path) =
        cache.record(jar, ExpectedHash(HashAlgo.SHA256, Hashing.hexOf(jar, HashAlgo.SHA256)))

    private fun runSteps(
        profile: NeoForgeInstallProfile,
        vanilla: VersionJson,
        clientJar: Path,
        javaExe: Path,
        staging: Path,
    ) {
        val libraries = profile.libraries.associate { it.name to artifactPath(it) }
        val variables = HashMap<String, String>()
        ZipFile(installerJar.toFile()).use { installer ->
            for ((key, value) in profile.data) {
                variables[key] = when {
                    value.client.startsWith("[") -> resolveArtifact(value.client, libraries, staging)
                    value.client.startsWith("'") -> value.client.removeSurrounding("'")
                    else -> extractData(installer, value.client.removePrefix("/"), staging)
                }
            }
        }
        variables["SIDE"] = CLIENT
        variables["MINECRAFT_JAR"] = clientJar.toAbsolutePath().toString()
        variables["MINECRAFT_VERSION"] = minecraftVersion
        variables["ROOT"] = staging.toAbsolutePath().toString()
        variables["INSTALLER"] = installerJar.toAbsolutePath().toString()

        // The installer has a step that downloads Mojang's mappings. The launcher fetches them itself instead, because it
        // can check them against the hash in Mojang's metadata.
        val mappings = vanilla.downloads["client_mappings"]
            ?: throw IOException("Mojang lists no client mappings for $minecraftVersion")
        val mappingsFile = Path.of(variables[MAPPINGS_KEY] ?: throw IOException("The NeoForge installer has no $MAPPINGS_KEY entry"))
        val steps = profile.processors
            .filter { it.sides == null || CLIENT in it.sides }
            .filterNot { MAPPINGS_TASK in it.args }
        Http.downloadVerified(mappings.url, mappingsFile, ExpectedHash(HashAlgo.SHA1, mappings.sha1))

        steps.forEachIndexed { index, step ->
            log("Preparing NeoForge: step ${index + 1} of ${steps.size}")
            val args = step.args.map { arg ->
                if (arg.startsWith("[")) resolveArtifact(arg, libraries, staging) else substitute(arg, variables)
            }
            runStep(step, args, libraries, javaExe, staging)
        }
    }

    /** Runs one step in its own Java process, and throws with the end of its output if it fails. */
    private fun runStep(
        step: NeoForgeInstallProfile.Processor,
        args: List<String>,
        libraries: Map<String, String>,
        javaExe: Path,
        staging: Path,
    ) {
        fun toolJar(name: String): Path =
            libraryFile(libraries[name] ?: throw IOException("The NeoForge installer does not list the tool $name"))

        val jar = toolJar(step.jar)
        val mainClass = JarFile(jar.toFile()).use { it.manifest?.mainAttributes?.getValue("Main-Class") }
            ?: throw IOException("${step.jar} has no main class")
        val classpath = (listOf(jar) + step.classpath.map(::toolJar)).distinct()
            .joinToString(File.pathSeparator) { it.toAbsolutePath().toString() }

        val output = Files.createTempFile(staging, "step-", ".log")
        val builder = ProcessBuilder(listOf(javaExe.toAbsolutePath().toString(), "-cp", classpath, mainClass) + args)
            .directory(staging.toFile())
            .redirectErrorStream(true)
            // Output goes to a file, so a step that prints a lot can never block on a full pipe.
            .redirectOutput(output.toFile())
        // Java options set for other programs on this computer must not change what the steps produce.
        builder.environment().keys.removeAll(JAVA_ENVIRONMENT)
        CurseForgeApi.removeKeyFrom(builder.environment())
        val process = builder.start()
        try {
            process.outputStream.close()
            if (!process.waitFor(STEP_LIMIT_MINUTES, TimeUnit.MINUTES)) {
                throw IOException("NeoForge setup stopped: ${step.jar} took longer than $STEP_LIMIT_MINUTES minutes")
            }
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                // On Windows the staging folder cannot be removed while the step still has files open in it.
                runCatching { process.waitFor(STOP_WAIT_SECONDS, TimeUnit.SECONDS) }
            }
        }
        if (process.exitValue() != 0) {
            val tail = String(Files.readAllBytes(output), StandardCharsets.UTF_8).trim().lines().takeLast(OUTPUT_LINES)
            tail.forEach(log)
            throw IOException("NeoForge setup failed: ${step.jar} ended with code ${process.exitValue()}: ${tail.lastOrNull().orEmpty()}")
        }
    }

    /** "[group:name:version]" is a library the installer lists, or else a file that a step reads or writes in [staging]. */
    private fun resolveArtifact(bracketed: String, libraries: Map<String, String>, staging: Path): String {
        val name = bracketed.removeSurrounding("[", "]")
        val library = libraries[name]
        val path = if (library != null) {
            libraryFile(library)
        } else {
            inside(staging, mavenPath(name)).also { Files.createDirectories(it.parent) }
        }
        return path.toAbsolutePath().toString()
    }

    private fun extractData(installer: ZipFile, name: String, staging: Path): String {
        val entry = installer.getEntry(name) ?: throw IOException("The NeoForge installer has no $name")
        val target = inside(staging, name)
        Files.createDirectories(target.parent)
        installer.getInputStream(entry).use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
        return target.toAbsolutePath().toString()
    }

    private fun bracketed(profile: NeoForgeInstallProfile, key: String): String {
        val value = profile.data[key]?.client.orEmpty()
        if (!value.startsWith("[")) throw IOException("The NeoForge installer does not say where $key goes")
        return value.removeSurrounding("[", "]")
    }

    private fun artifactPath(lib: Library): String = artifactOf(lib).path

    private fun fetchTask(lib: Library): FileTask {
        val artifact = artifactOf(lib)
        return FileTask(artifact.url, libraryFile(artifact.path), ExpectedHash(HashAlgo.SHA1, artifact.sha1))
    }

    private fun artifactOf(lib: Library) =
        lib.downloads?.artifact ?: throw IOException("NeoForge library ${lib.name} has no download")

    private fun libraryFile(relative: String): Path = inside(librariesDir, relative)

    private fun mavenPath(coordinates: String): String = GameInstaller.mavenPath(coordinates)

    private fun <T> readJson(zip: ZipFile, name: String, serializer: KSerializer<T>): T {
        val entry = zip.getEntry(name) ?: throw IOException("The NeoForge installer has no $name")
        val text = zip.getInputStream(entry).use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
        return json.decodeFromString(serializer, text)
    }

    companion object {
        private const val MAVEN = "https://maven.neoforged.net/releases"
        private const val COORDINATES = "net.neoforged:neoforge"
        private const val CLIENT = "client"
        private const val MAPPINGS_KEY = "MOJMAPS"
        private const val MAPPINGS_TASK = "DOWNLOAD_MOJMAPS"
        private const val STAGING_PREFIX = ".neoforge-staging-"
        private const val OUTPUT_LINES = 20

        /** The slowest step takes about 15 seconds on a laptop, so this only stops a step that hangs. */
        private const val STEP_LIMIT_MINUTES = 15L
        private const val STOP_WAIT_SECONDS = 10L

        private val JAVA_ENVIRONMENT = setOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH")

        private val VARIABLE = Regex("""\{([A-Z0-9_]+)}""")

        /** Pinned by hand when the NeoForge version changes. See docs/NEOFORGE.md. */
        internal val PINS = mapOf(
            "21.1.268" to NeoForgePins(
                installerSha256 = "6e9da1f350ab34b303ebdec2d446389bd176632d84b61f7ba52eb5a80086c8ff",
                builtJars = mapOf(
                    "MC_SRG" to "a08d567e265007b82abcefebcf1702c97beacd6bec7ffd01c5631b8eeb4bffb5",
                    "MC_EXTRA" to "c15cde45f71f05184fe7700f4be7682a61e7afff69a2f5f2520ea0afaacb2a3e",
                    "PATCHED" to "2916df6a46a7b080fa99b8271ec725aed7bfbe16949100b168cc0aeb4da7a871",
                ),
            ),
        )

        /** Replaces "{NAME}" with its value. An unknown name is an error, because the step would write to a wrong place. */
        internal fun substitute(arg: String, variables: Map<String, String>): String =
            VARIABLE.replace(arg) { match ->
                variables[match.groupValues[1]] ?: throw IOException("The NeoForge installer uses an unknown value: ${match.value}")
            }

        /**
         * SHA-256 over the names and contents of the files in [jar], in name order. The jar's own bytes are not used,
         * because they depend on how the Java version and system compress files, while the contents do not.
         */
        internal fun contentDigest(jar: Path): String {
            val digest = MessageDigest.getInstance("SHA-256")
            ZipFile(jar.toFile()).use { zip ->
                val entries = zip.entries().asSequence().filterNot { it.isDirectory }.sortedBy { it.name }.toList()
                val buffer = ByteArray(64 * 1024)
                for (entry in entries) {
                    val content = MessageDigest.getInstance("SHA-256")
                    zip.getInputStream(entry).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            content.update(buffer, 0, read)
                        }
                    }
                    digest.update(entry.name.toByteArray(StandardCharsets.UTF_8))
                    digest.update(0)
                    digest.update(content.digest())
                }
            }
            return HexFormat.of().formatHex(digest.digest())
        }

        /** [relative] under [root]. A path that would leave [root] is refused. */
        private fun inside(root: Path, relative: String): Path {
            val base = root.toAbsolutePath().normalize()
            val file = base.resolve(relative).normalize()
            require(file.startsWith(base) && file != base) { "Path leaves its folder: $relative" }
            return file
        }
    }
}
