package dev.lickity.launcher.install

import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.io.deleteRecursively
import dev.lickity.launcher.io.writeAtomic
import dev.lickity.launcher.mojang.AssetIndex
import dev.lickity.launcher.mojang.FabricProfile
import dev.lickity.launcher.mojang.Library
import dev.lickity.launcher.mojang.Rules
import dev.lickity.launcher.mojang.VersionEntry
import dev.lickity.launcher.mojang.VersionJson
import dev.lickity.launcher.mojang.VersionManifest
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Hashing
import dev.lickity.launcher.net.Http
import dev.lickity.launcher.pack.PackManifest
import dev.lickity.launcher.pack.PackMod
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** Everything the launcher needs to start the game, with every file verified. */
data class InstalledGame(
    val vanilla: VersionJson,
    val fabric: FabricProfile,
    val classpath: List<Path>,
    val natives: Path,
    val assetsDir: Path,
    val gameDir: Path,
)

/**
 * Installs Minecraft, Fabric, and the pack mods. Every file is checked against a hash from a trusted source
 * before it is used:
 *   - Mojang files: SHA-1 from Mojang's version metadata and asset index
 *   - Fabric libraries: the strongest hash in the Fabric profile, or a pinned SHA-256 where the profile has none
 *   - Pack mods: SHA-512 from pack.json
 *
 * Downloads run in parallel. A file that is already verified and unchanged is not read again (see [VerifiedFiles]).
 * If Mojang's or Fabric's metadata servers cannot be reached, an install that already completed still starts.
 */
class GameInstaller(
    private val pack: PackManifest,
    private val log: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mc = AppPaths.minecraftDir
    private val mcVersion = pack.minecraft

    /** One file to fetch and verify. */
    private data class FileTask(val url: String, val dest: Path, val expected: ExpectedHash)

    /** Installs or repairs the game. Also repairs the pack mods when they are already installed. */
    fun install(settings: LauncherSettings): InstalledGame {
        val cache = VerifiedFiles.open(AppPaths.dataDir)
        try {
            val vanilla = installVanilla(cache)
            val fabric = installFabric(cache)
            val clientJar = mc.resolve("versions").resolve(mcVersion).resolve("$mcVersion.jar")
            val assetsDir = mc.resolve("assets")

            val tasks = ArrayList<FileTask>()
            val client = vanilla.downloads["client"] ?: throw IOException("No client download for $mcVersion")
            tasks += FileTask(client.url, clientJar, ExpectedHash(HashAlgo.SHA1, client.sha1))
            for (lib in vanilla.libraries) {
                if (!Rules.allowed(lib.rules)) continue
                val artifact = lib.downloads?.artifact ?: continue
                tasks += FileTask(artifact.url, libraryFile(artifact.path), ExpectedHash(HashAlgo.SHA1, artifact.sha1))
            }
            for (lib in fabric.libraries) {
                val relative = mavenPath(lib.name)
                val base = (lib.url ?: "https://maven.fabricmc.net/").trimEnd('/')
                tasks += FileTask("$base/$relative", libraryFile(relative), strongestHash(lib))
            }
            tasks += assetTasks(vanilla, cache, assetsDir)

            runParallel(tasks, cache)

            val natives = installNatives(vanilla)
            if (modsPresent()) syncMods(settings, cache)

            return InstalledGame(
                vanilla = vanilla,
                fabric = fabric,
                // Path is Iterable<Path> (its segments), so the jar is wrapped in a list before it is added.
                classpath = collectClasspath(vanilla, fabric) + listOf(clientJar),
                natives = natives,
                assetsDir = assetsDir,
                gameDir = AppPaths.gameDir,
            )
        } finally {
            cache.save()
        }
    }

    /**
     * Installs the pack's client mods into the instance. This is a separate step from installing the game, and the
     * user starts it on purpose, because the result is a modded version of Minecraft. Optional mods are installed
     * only when the user enabled them. Jars the launcher placed earlier and no longer wants are removed. Jars the
     * user added themselves are never touched.
     */
    fun installMods(settings: LauncherSettings) {
        val cache = VerifiedFiles.open(AppPaths.dataDir)
        try {
            syncMods(settings, cache)
        } finally {
            cache.save()
        }
    }

    private fun installVanilla(cache: VerifiedFiles): VersionJson {
        log("Checking Minecraft $mcVersion")
        val versionFile = mc.resolve("versions").resolve(mcVersion).resolve("$mcVersion.json")
        val entry = fetchManifestEntry()
        if (entry != null) {
            cache.fetchVerified(entry.url, versionFile, ExpectedHash(HashAlgo.SHA1, entry.sha1))
        } else {
            cache.lastVerified(versionFile)
                ?: throw IOException("Minecraft $mcVersion needs a first-time internet connection to download its metadata")
            log("Offline: using the saved Minecraft metadata")
        }
        return json.decodeFromString(VersionJson.serializer(), Files.readString(versionFile))
    }

    /** The manifest entry for this version, or null when Mojang's manifest cannot be reached. */
    private fun fetchManifestEntry(): VersionEntry? {
        val resp = try {
            Http.get(MANIFEST_URL)
        } catch (ignored: IOException) {
            return null
        }
        if (resp.status !in 200..299) return null
        val manifest = json.decodeFromString(VersionManifest.serializer(), resp.body)
        return manifest.versions.firstOrNull { it.id == mcVersion }
            ?: throw IOException("Minecraft $mcVersion is not listed in Mojang's version manifest")
    }

    private fun installFabric(cache: VerifiedFiles): FabricProfile {
        log("Checking Fabric ${pack.fabric}")
        val id = "fabric-loader-${pack.fabric}-$mcVersion"
        val profileFile = mc.resolve("versions").resolve(id).resolve("$id.json")
        val url = "https://meta.fabricmc.net/v2/versions/loader/$mcVersion/${pack.fabric}/profile/json"

        val body: String = try {
            val resp = Http.get(url)
            if (resp.status !in 200..299) throw IOException("Fabric profile unavailable (HTTP ${resp.status})")
            val bytes = resp.body.toByteArray(StandardCharsets.UTF_8)
            writeAtomic(profileFile, bytes)
            // Fabric publishes no hash for its profile, so the saved copy's own hash is recorded for later runs.
            cache.record(profileFile, ExpectedHash(HashAlgo.SHA256, Hashing.hexOf(bytes, HashAlgo.SHA256)))
            resp.body
        } catch (ignored: IOException) {
            cache.lastVerified(profileFile)
                ?: throw IOException("Fabric ${pack.fabric} needs a first-time internet connection to download its profile")
            log("Offline: using the saved Fabric profile")
            Files.readString(profileFile)
        }
        return json.decodeFromString(FabricProfile.serializer(), body)
    }

    /** Vanilla libraries first. Fabric's entries replace vanilla entries with the same group and artifact. */
    private fun collectClasspath(vanilla: VersionJson, fabric: FabricProfile): List<Path> {
        val byKey = LinkedHashMap<String, Path>()
        for (lib in vanilla.libraries) {
            if (!Rules.allowed(lib.rules) || isNativeOnly(lib)) continue
            val artifact = lib.downloads?.artifact ?: continue
            byKey[groupArtifact(lib.name)] = libraryFile(artifact.path)
        }
        for (lib in fabric.libraries) {
            byKey[groupArtifact(lib.name)] = libraryFile(mavenPath(lib.name))
        }
        return byKey.values.toList()
    }

    /** One task per asset object. The asset index itself is fetched and verified first. */
    private fun assetTasks(version: VersionJson, cache: VerifiedFiles, assetsDir: Path): List<FileTask> {
        val indexFile = assetsDir.resolve("indexes").resolve("${version.assetIndex.id}.json")
        cache.fetchVerified(version.assetIndex.url, indexFile, ExpectedHash(HashAlgo.SHA1, version.assetIndex.sha1))
        val index = json.decodeFromString(AssetIndex.serializer(), Files.readString(indexFile))
        return index.objects.values.map { obj ->
            val prefix = obj.hash.substring(0, 2)
            FileTask(
                url = "$ASSET_BASE/$prefix/${obj.hash}",
                dest = assetsDir.resolve("objects").resolve(prefix).resolve(obj.hash),
                expected = ExpectedHash(HashAlgo.SHA1, obj.hash),
            )
        }
    }

    /**
     * Fetches and verifies [tasks] on a small pool of threads. Each destination is fetched once, even when several
     * asset names share one hash, because two writers on one file would race. The first failure is rethrown and the
     * remaining work is cancelled. Files that are already verified are skipped.
     */
    private fun runParallel(tasks: List<FileTask>, cache: VerifiedFiles) {
        val byDest = LinkedHashMap<Path, FileTask>()
        for (t in tasks) {
            val key = t.dest.toAbsolutePath().normalize()
            val prior = byDest.putIfAbsent(key, t) ?: continue
            require(prior.expected.algo == t.expected.algo && prior.expected.normalized == t.expected.normalized) {
                "Two different files are expected at $key"
            }
        }
        val unique = byDest.values.toList()
        if (unique.isEmpty()) return
        log("Checking ${unique.size} files")

        val pool = Executors.newFixedThreadPool(WORKERS) { r ->
            Thread(r, "lickity-download").apply { isDaemon = true }
        }
        val futures = unique.map { t -> pool.submit<Unit> { cache.fetchVerified(t.url, t.dest, t.expected) } }
        try {
            var done = 0
            for (future in futures) {
                try {
                    future.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
                done++
                if (done % 500 == 0) log("Verified $done / ${unique.size} files")
            }
        } catch (e: Throwable) {
            futures.forEach { it.cancel(true) }
            throw e
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)
        }
    }

    /**
     * Extracts the native libraries into a folder named after their contents. A folder that already exists for these
     * contents is reused as is, so a game running from it is never overwritten.
     */
    private fun installNatives(version: VersionJson): Path {
        val nativeArtifacts = version.libraries
            .filter { Rules.allowed(it.rules) && isNativeOnly(it) }
            .mapNotNull { it.downloads?.artifact }
        val key = Hashing.hexOf(
            nativeArtifacts.joinToString("\n") { it.sha1 }.toByteArray(StandardCharsets.UTF_8),
            HashAlgo.SHA256,
        ).take(KEY_LENGTH)
        val natives = mc.resolve("natives")
        val dir = natives.resolve("$mcVersion-$key")
        val marker = dir.resolve(COMPLETE_MARKER)
        if (Files.isRegularFile(marker) && Files.readString(marker).trim() == key) return dir

        // Extract into a fresh folder, then rename it into place, so an interrupted extraction is never reused.
        val partial = natives.resolve("$mcVersion-$key.partial")
        deleteRecursively(partial)
        Files.createDirectories(partial)
        for (artifact in nativeArtifacts) {
            extractNativeJar(libraryFile(artifact.path), partial)
        }
        Files.writeString(partial.resolve(COMPLETE_MARKER), key)
        deleteRecursively(dir)
        Files.move(partial, dir)
        return dir
    }

    /** Extracts a LWJGL native library into [destination], skipping META-INF. Entries may not leave [destination]. */
    private fun extractNativeJar(jar: Path, destination: Path) {
        val root = destination.normalize()
        ZipInputStream(Files.newInputStream(jar)).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entry ->
                if (entry.isDirectory || entry.name.startsWith("META-INF/")) return@forEach
                val out = root.resolve(entry.name).normalize()
                require(out.startsWith(root)) { "Unsafe path in a native library: ${entry.name}" }
                Files.createDirectories(out.parent)
                Files.copy(zip, out, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    /**
     * Brings the instance's mods in line with the pack and the user's settings.
     *
     * Every wanted mod is downloaded into a staging folder first. Nothing in mods/ changes unless all of them
     * verify, so a failed update never leaves a mix of old and new mods behind. Mods that are already verified and
     * unchanged are skipped.
     */
    private fun syncMods(settings: LauncherSettings, cache: VerifiedFiles) {
        val modsDir = AppPaths.gameDir.resolve("mods")
        Files.createDirectories(modsDir)
        val wanted: List<PackMod> = pack.mods.filter { it.side != "server" && isEnabled(it, settings) }
        for (mod in wanted) {
            require(isSafeJarName(mod.filename)) { "Unsafe mod file name in pack.json: ${mod.filename}" }
        }
        val wantedNames = wanted.map { it.filename }.toSet()

        val needed = wanted.filterNot { mod ->
            isVerified(cache, modsDir.resolve(mod.filename), ExpectedHash(HashAlgo.SHA512, mod.sha512))
        }
        if (needed.isNotEmpty()) {
            val staging = modsDir.resolve(STAGING_DIR)
            deleteRecursively(staging)
            Files.createDirectories(staging)
            try {
                runParallel(
                    needed.map { mod ->
                        FileTask(mod.url, staging.resolve(mod.filename), ExpectedHash(HashAlgo.SHA512, mod.sha512))
                    },
                    cache,
                )
                for (mod in needed) {
                    val target = modsDir.resolve(mod.filename)
                    Files.move(
                        staging.resolve(mod.filename),
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                    cache.record(target, ExpectedHash(HashAlgo.SHA512, mod.sha512))
                    log("Installed ${mod.name}")
                }
            } finally {
                deleteRecursively(staging)
            }
        }

        // Remove jars the launcher installed earlier that the pack no longer lists. Only plain jar names are accepted,
        // so an edited list cannot make the launcher delete anything outside the mods folder.
        val managedList = modsDir.resolve(MANAGED_LIST)
        if (Files.isRegularFile(managedList)) {
            for (line in Files.readAllLines(managedList)) {
                val name = line.trim()
                if (name.isEmpty() || name in wantedNames) continue
                if (!isSafeJarName(name)) {
                    log("Skipped an unexpected name in the mod list: $name")
                    continue
                }
                if (Files.deleteIfExists(modsDir.resolve(name))) log("Removed a mod no longer in the pack: $name")
            }
        }
        val listText = wantedNames.sorted().joinToString(separator = "", postfix = "") { "$it\n" }
        writeAtomic(managedList, listText.toByteArray(StandardCharsets.UTF_8))
    }

    /** True if [path] already holds exactly the bytes [expected] describes. Hashes it only when the cache cannot vouch. */
    private fun isVerified(cache: VerifiedFiles, path: Path, expected: ExpectedHash): Boolean {
        if (cache.isCurrent(path, expected)) return true
        if (!Hashing.matches(path, expected)) return false
        cache.record(path, expected)
        return true
    }

    private fun isEnabled(mod: PackMod, settings: LauncherSettings): Boolean = when {
        !mod.optional -> true
        mod.id == "sodium" -> settings.enableSodium
        mod.id == "entityculling" -> settings.enableEntityCulling
        else -> mod.defaultOn
    }

    /** A file under the Mojang libraries folder. Rejects any path that would leave that folder. */
    private fun libraryFile(relative: String): Path {
        val root = mc.resolve("libraries").normalize()
        val file = root.resolve(relative).normalize()
        require(file.startsWith(root)) { "Library path leaves the libraries folder: $relative" }
        return file
    }

    private fun isNativeOnly(lib: Library): Boolean = lib.name.contains(":natives-")

    private fun strongestHash(lib: Library): ExpectedHash {
        lib.sha512?.let { return ExpectedHash(HashAlgo.SHA512, it) }
        lib.sha256?.let { return ExpectedHash(HashAlgo.SHA256, it) }
        lib.sha1?.let { return ExpectedHash(HashAlgo.SHA1, it) }
        PINNED_SHA256[lib.name]?.let { return ExpectedHash(HashAlgo.SHA256, it) }
        throw IOException("Fabric library ${lib.name} has no hash in its profile or pins; refusing to install it")
    }

    companion object {
        /** Download threads: enough to hide network latency without flooding the connection. */
        private const val WORKERS = 8

        /** After a failure, how long to wait for cancelled downloads to stop before the installer returns. */
        private const val SHUTDOWN_WAIT_SECONDS = 15L

        private const val MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        private const val ASSET_BASE = "https://resources.download.minecraft.net"
        private const val STAGING_DIR = ".lickity-staging"
        private const val MANAGED_LIST = ".lickity-managed"
        private const val COMPLETE_MARKER = ".lickity-complete"
        private const val KEY_LENGTH = 16

        /** Mod file names must be a bare name ending in .jar: no folders, no "..". */
        private val SAFE_JAR_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]*\\.jar$")

        fun isSafeJarName(name: String): Boolean = SAFE_JAR_NAME.matches(name)

        /** True once the pack mods have been installed for this instance. */
        fun modsPresent(): Boolean =
            Files.isRegularFile(AppPaths.gameDir.resolve("mods").resolve(MANAGED_LIST))

        /**
         * SHA-256 pins for the two Fabric libraries whose profile entries list no hash. Each value is the hash of the
         * jar that maven.fabricmc.net serves. The installer checks every download against these, so a different jar
         * stops the install.
         */
        private val PINNED_SHA256 = mapOf(
            "net.fabricmc:intermediary:1.21.1" to "6059157dfb4a536ec151697004f74f6004b7d346b289c2f89849e0e585aa36fa",
            "net.fabricmc:fabric-loader:0.20.1" to "d0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad",
        )

        /** group:artifact:version[:classifier] to the Maven repository path. */
        fun mavenPath(coordinates: String): String {
            val parts = coordinates.split(":")
            require(parts.size >= 3) { "Bad Maven coordinates: $coordinates" }
            val (group, artifact, version) = Triple(parts[0], parts[1], parts[2])
            val classifier = parts.getOrNull(3)?.let { "-$it" } ?: ""
            return "${group.replace('.', '/')}/$artifact/$version/$artifact-$version$classifier.jar"
        }

        private fun groupArtifact(coordinates: String): String {
            val parts = coordinates.split(":")
            return "${parts[0]}:${parts[1]}"
        }
    }
}
