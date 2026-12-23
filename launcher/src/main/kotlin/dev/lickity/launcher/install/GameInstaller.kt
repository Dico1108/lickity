package dev.lickity.launcher.install

import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.io.deleteRecursively
import dev.lickity.launcher.io.deleteStaleStaging
import dev.lickity.launcher.io.isRegularFileChecked
import dev.lickity.launcher.io.moveWithRetry
import dev.lickity.launcher.io.publishDirectory
import dev.lickity.launcher.io.syncTree
import dev.lickity.launcher.io.writeAtomic
import dev.lickity.launcher.mojang.AssetIndex
import dev.lickity.launcher.mojang.FabricProfile
import dev.lickity.launcher.mojang.Library
import dev.lickity.launcher.mojang.LoaderProfile
import dev.lickity.launcher.mojang.Rules
import dev.lickity.launcher.mojang.VersionEntry
import dev.lickity.launcher.mojang.VersionJson
import dev.lickity.launcher.mojang.VersionManifest
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Hashing
import dev.lickity.launcher.net.Http
import dev.lickity.launcher.pack.ModLoader
import dev.lickity.launcher.pack.PackManifest
import dev.lickity.launcher.pack.PackMod
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream

/** Everything the launcher needs to start the game, with every file verified. */
data class InstalledGame(
    val vanilla: VersionJson,
    val loader: LoaderProfile,
    val classpath: List<Path>,
    val librariesDir: Path,
    val natives: Path,
    val assetsDir: Path,
    val gameDir: Path,
)

/**
 * True when a Fabric profile can be used for this Minecraft version: it names the version it extends, has a main class,
 * and lists the loader libraries. Fabric always lists them, so a profile without them would save a game that cannot start.
 */
internal fun isUsableFabricProfile(profile: FabricProfile, minecraftVersion: String): Boolean =
    profile.inheritsFrom == minecraftVersion && profile.mainClass.isNotBlank() && profile.libraries.isNotEmpty()

/**
 * Installs Minecraft, the pack's mod loader, and the pack mods. Every file is checked against a hash from a trusted source
 * before it is used:
 *   - Mojang files: SHA-1 from Mojang's version metadata and asset index
 *   - Fabric libraries: the strongest hash in the Fabric profile, or a pinned SHA-256 where the profile has none
 *   - NeoForge: a pinned installer, and the hashes it lists (see [NeoForgeInstaller])
 *   - Pack mods: SHA-512 from the pack
 *
 * Downloads run in parallel. A file that is already verified and unchanged is not read again (see [VerifiedFiles]).
 * If Mojang's or Fabric's metadata servers cannot be reached, an install that already completed still starts.
 */
class GameInstaller(
    private val pack: PackManifest,
    /** The game folder to prepare. An imported modpack has its own. */
    private val gameDir: Path,
    private val log: (String) -> Unit,
) {
    /** Prepares the game folder of Lickity's own pack. */
    constructor(pack: PackManifest, log: (String) -> Unit) : this(pack, AppPaths.gameDir(pack.loader), log)

    private val json = Json { ignoreUnknownKeys = true }
    private val mc = AppPaths.minecraftDir
    private val mcVersion = pack.minecraft
    private val librariesDir = mc.resolve("libraries")

    /** What installing the loader adds to the game. */
    private class LoaderInstall(
        val profile: LoaderProfile,
        val tasks: List<FileTask>,
        /** Library names and files, in order. */
        val libraries: List<Pair<String, Path>>,
        /** Runs after every file in [tasks], and Mojang's client jar, is in place. */
        val finish: (clientJar: Path) -> Unit = {},
    )

    /**
     * Installs or repairs the game. Also repairs the pack mods when they are already installed. [javaExe] runs
     * NeoForge's setup steps the first time.
     */
    fun install(settings: LauncherSettings, javaExe: Path): InstalledGame {
        val cache = VerifiedFiles.open(AppPaths.dataDir)
        try {
            val vanilla = installVanilla(cache)
            val loader = when (pack.loader) {
                ModLoader.FABRIC -> prepareFabric(cache)
                ModLoader.NEOFORGE -> prepareNeoForge(cache, vanilla, javaExe)
            }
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
            tasks += loader.tasks
            tasks += assetTasks(vanilla, cache, assetsDir)

            Downloads.fetchAll(tasks, cache, log)
            loader.finish(clientJar)

            val natives = installNatives(vanilla)
            // An unreadable managed list stops the install here. Reading it as missing would skip the mod repair silently.
            if (managedListExists(gameDir)) syncMods(settings, cache)

            return InstalledGame(
                vanilla = vanilla,
                loader = loader.profile,
                classpath = collectClasspath(vanilla, loader.libraries) + when (pack.loader) {
                    // Path is Iterable<Path> (its segments), so the jar is wrapped in a list before it is added.
                    ModLoader.FABRIC -> listOf(clientJar)
                    // NeoForge finds its patched copy of the game in the libraries folder. Mojang's own jar must stay off
                    // the class path, or the game's classes would be there twice.
                    ModLoader.NEOFORGE -> emptyList()
                },
                librariesDir = librariesDir,
                natives = natives,
                assetsDir = assetsDir,
                gameDir = gameDir,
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
            // Saved now, not only at the end of the install: a stop before then would leave this file without a record,
            // and the offline start needs one.
            cache.save()
        } else {
            cache.lastVerified(versionFile)
                ?: throw IOException("Minecraft $mcVersion needs a first-time internet connection to download its metadata")
            log("Minecraft metadata server unavailable right now; using the saved copy.")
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

    private fun prepareFabric(cache: VerifiedFiles): LoaderInstall {
        val fabric = installFabric(cache)
        return LoaderInstall(
            profile = LoaderProfile(fabric.id, fabric.mainClass),
            tasks = fabric.libraries.map { lib ->
                val relative = mavenPath(lib.name)
                val base = (lib.url ?: "https://maven.fabricmc.net/").trimEnd('/')
                FileTask("$base/$relative", libraryFile(relative), strongestHash(lib))
            },
            libraries = fabric.libraries.map { it.name to libraryFile(mavenPath(it.name)) },
        )
    }

    private fun prepareNeoForge(cache: VerifiedFiles, vanilla: VersionJson, javaExe: Path): LoaderInstall {
        val installer = NeoForgeInstaller(pack.loaderVersion, mcVersion, librariesDir, cache, log)
        val metadata = installer.loadMetadata()
        val version = metadata.version
        return LoaderInstall(
            profile = LoaderProfile(version.id, version.mainClass, version.arguments),
            tasks = installer.runtimeTasks(metadata),
            libraries = version.libraries.mapNotNull { lib ->
                lib.downloads?.artifact?.let { lib.name to libraryFile(it.path) }
            },
            finish = { clientJar -> installer.buildGame(metadata, vanilla, clientJar, javaExe) },
        )
    }

    private fun installFabric(cache: VerifiedFiles): FabricProfile {
        log("Checking Fabric ${pack.loaderVersion}")
        val id = "fabric-loader-${pack.loaderVersion}-$mcVersion"
        val profileFile = mc.resolve("versions").resolve(id).resolve("$id.json")
        val url = "https://meta.fabricmc.net/v2/versions/loader/$mcVersion/${pack.loaderVersion}/profile/json"

        // Only the download and its check fall back to the saved copy. A failure to write the file is handled below, so it
        // is not reported as a server outage.
        val (profile, bytes) = try {
            val resp = Http.get(url)
            if (resp.status !in 200..299) throw IOException("Fabric profile unavailable (HTTP ${resp.status})")
            // Parse before writing, so a 2xx body that is not a profile never replaces the saved copy.
            val parsed = json.decodeFromString(FabricProfile.serializer(), resp.body)
            // A profile for another version, or one without its libraries, is rejected here, so it is never saved.
            if (!isUsableFabricProfile(parsed, mcVersion)) throw SerializationException("Fabric profile is not usable")
            parsed to resp.body.toByteArray(StandardCharsets.UTF_8)
        } catch (ignored: IOException) {
            return savedFabricProfile(cache, profileFile, "server unavailable right now")
        } catch (ignored: SerializationException) {
            return savedFabricProfile(cache, profileFile, "response was not a valid profile")
        }
        // Fabric publishes no hash for its profile, so the saved copy's own hash is recorded for later runs.
        val expected = ExpectedHash(HashAlgo.SHA256, Hashing.hexOf(bytes, HashAlgo.SHA256))
        if (!cache.isCurrent(profileFile, expected)) {
            try {
                // Written only when the content changed, so an unchanged file keeps its modification time and the cache
                // still vouches for it.
                if (!hasContent(profileFile, bytes)) writeAtomic(profileFile, bytes)
                cache.record(profileFile, expected)
                // Saved now, not at the end of the install. A stop before then would leave a changed profile that the
                // offline start cannot use.
                cache.save()
            } catch (e: IOException) {
                // The downloaded profile is valid, so this start uses it. Only the copy kept for offline starts is missing.
                log("Could not save the Fabric profile for offline starts: ${e.message}")
            }
        }
        return profile
    }

    /**
     * The saved Fabric profile, used when the server gives no usable one. The cache must still vouch for the file,
     * and the file must parse. Otherwise the install stops with the first-time error, because there is no profile
     * to start the game with.
     */
    private fun savedFabricProfile(cache: VerifiedFiles, profileFile: Path, reason: String): FabricProfile {
        val saved = if (cache.lastVerified(profileFile) != null && Files.isRegularFile(profileFile)) {
            try {
                json.decodeFromString(FabricProfile.serializer(), Files.readString(profileFile))
                    .takeIf { isUsableFabricProfile(it, mcVersion) }
            } catch (ignored: IOException) {
                null
            } catch (ignored: SerializationException) {
                null
            }
        } else {
            null
        }
        if (saved == null) {
            throw IOException("Fabric ${pack.loaderVersion} needs a first-time internet connection to download its profile")
        }
        log("Fabric metadata $reason; using the saved copy.")
        return saved
    }

    /** True if [path] already holds exactly [bytes]. A file that cannot be read counts as different. */
    private fun hasContent(path: Path, bytes: ByteArray): Boolean =
        try {
            Files.isRegularFile(path) && Files.readAllBytes(path).contentEquals(bytes)
        } catch (ignored: IOException) {
            false
        }

    /** Vanilla libraries first. The loader's entries replace vanilla entries with the same group and artifact. */
    private fun collectClasspath(vanilla: VersionJson, loaderLibraries: List<Pair<String, Path>>): List<Path> {
        val byKey = LinkedHashMap<String, Path>()
        for (lib in vanilla.libraries) {
            if (!Rules.allowed(lib.rules) || isNativeOnly(lib)) continue
            val artifact = lib.downloads?.artifact ?: continue
            byKey[groupArtifact(lib.name)] = libraryFile(artifact.path)
        }
        for ((name, file) in loaderLibraries) {
            byKey[groupArtifact(name)] = file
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
        if (hasCompleteMarker(dir, key)) return dir

        // Extract into a private staging folder, then publish it under the final name only when it is complete.
        // Each launcher extracts into its own staging folder, so an interrupted extraction is never reused.
        Files.createDirectories(natives)
        // Earlier builds extracted into a folder named without the dash after ".partial". It is removed as they did.
        deleteRecursively(natives.resolve("$mcVersion-$key.partial"))
        val prefix = "$mcVersion-$key.partial-"
        deleteStaleStaging(natives, prefix)
        val staging = Files.createTempDirectory(natives, prefix)
        try {
            for (artifact in nativeArtifacts) {
                extractNativeJar(libraryFile(artifact.path), staging)
            }
            Files.writeString(staging.resolve(COMPLETE_MARKER), key)
            // Every file is flushed before the rename, so a power cut cannot leave a published folder with empty files.
            syncTree(staging)
            return publishDirectory(staging, dir, COMPLETE_MARKER) { folder -> holdsCompleteMarker(folder, key) }
        } finally {
            runCatching { deleteRecursively(staging) }
        }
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
     * Every wanted mod is downloaded and verified in a staging folder first, so a failed download changes nothing
     * in mods/. Each jar then replaces its old copy with an atomic rename, retried briefly on Windows. If a rename
     * still fails, the sync stops with an error, and mods/ can hold a mix of old and new jars until a later sync
     * succeeds. install() repairs the mods only when the managed list exists (see managedListExists), so a failed
     * repair there also stops the install. Mods that are already verified and unchanged are skipped.
     */
    private fun syncMods(settings: LauncherSettings, cache: VerifiedFiles) {
        val modsDir = gameDir.resolve("mods")
        Files.createDirectories(modsDir)
        val wanted: List<PackMod> = pack.mods.filter { it.side != "server" && isEnabled(it, settings) }
        for (mod in wanted) {
            require(isSafeJarName(mod.filename)) { "Unsafe mod file name in the pack: ${mod.filename}" }
        }
        val wantedNames = wanted.map { it.filename }.toSet()

        val needed = wanted.filterNot { mod ->
            isVerified(cache, modsDir.resolve(mod.filename), ExpectedHash(HashAlgo.SHA512, mod.sha512))
        }
        if (needed.isNotEmpty()) {
            // Each sync downloads into its own folder, so two launcher windows never delete each other's downloads.
            deleteStaleStaging(modsDir, STAGING_PREFIX)
            val staging = Files.createTempDirectory(modsDir, "$STAGING_PREFIX-")
            try {
                Downloads.fetchAll(
                    needed.map { mod ->
                        FileTask(mod.url, staging.resolve(mod.filename), ExpectedHash(HashAlgo.SHA512, mod.sha512))
                    },
                    cache,
                    log,
                )
                for (mod in needed) {
                    val target = modsDir.resolve(mod.filename)
                    moveWithRetry(
                        staging.resolve(mod.filename),
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                    cache.record(target, ExpectedHash(HashAlgo.SHA512, mod.sha512))
                    log("Installed ${mod.name}")
                }
            } finally {
                // A leftover staging folder is ignored, so a failed removal cannot hide the error that stopped the sync.
                runCatching { deleteRecursively(staging) }
                // The staging downloads are no longer needed, so the cache forgets them rather than growing with each update.
                cache.forgetFolder(staging)
            }
        }

        // Jars the launcher installed earlier that the pack no longer lists are removed first (see removeUnlistedMods).
        val managedList = modsDir.resolve(MANAGED_LIST)
        removeUnlistedMods(modsDir, managedList, wantedNames, log)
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
        val root = librariesDir.normalize()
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
        private const val MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        private const val ASSET_BASE = "https://resources.download.minecraft.net"
        /** Prefix of the per-sync staging folders in mods/. Folders left by an interrupted sync are removed after an hour. */
        private const val STAGING_PREFIX = ".lickity-staging"
        private const val MANAGED_LIST = ".lickity-managed"
        private const val COMPLETE_MARKER = ".lickity-complete"
        private const val KEY_LENGTH = 16

        /** Mod file names must be a bare name ending in .jar: no folders, no "..". */
        private val SAFE_JAR_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]*\\.jar$")

        fun isSafeJarName(name: String): Boolean = SAFE_JAR_NAME.matches(name)

        /** The pack mod file names the launcher installed for [gameDir]. Empty before the first mod install. */
        fun managedNames(gameDir: Path): Set<String> {
            val list = gameDir.resolve("mods").resolve(MANAGED_LIST)
            if (!isRegularFileChecked(list)) return emptySet()
            return Files.readAllLines(list).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }

        /**
         * True if [folder] holds the completion marker for [key], which is written last when extraction finishes. A marker
         * that cannot be read, or whose bytes are not text, counts as missing, so the folder is extracted again.
         */
        internal fun hasCompleteMarker(folder: Path, key: String): Boolean = try {
            holdsCompleteMarker(folder, key)
        } catch (ignored: IOException) {
            false
        }

        /**
         * As [hasCompleteMarker], but a read error is thrown, so publishing keeps the folder instead of replacing it. A marker
         * removed between the check and the read is missing, not an error. [read] is a parameter only so that a test can make
         * the read fail.
         */
        internal fun holdsCompleteMarker(folder: Path, key: String, read: (Path) -> ByteArray = Files::readAllBytes): Boolean {
            val marker = folder.resolve(COMPLETE_MARKER)
            if (!isRegularFileChecked(marker)) return false
            val bytes = try {
                read(marker)
            } catch (removed: NoSuchFileException) {
                return false
            }
            // Bytes that are not UTF-8 decode to replacement characters, which never equal the key.
            return String(bytes, StandardCharsets.UTF_8).trim() == key
        }

        /**
         * True once the pack mods have been installed for this instance. A list that cannot be inspected counts as not
         * installed here, so Play stays off until the list can be read. install() uses [managedListExists] instead, which
         * stops with an error.
         */
        fun modsPresent(gameDir: Path): Boolean = try {
            managedListExists(gameDir)
        } catch (ignored: IOException) {
            false
        }

        /**
         * True if the managed mod list exists in [gameDir]. A list that cannot be inspected throws, so the caller stops with
         * an error. A missing list is not an error.
         */
        internal fun managedListExists(gameDir: Path): Boolean =
            isRegularFileChecked(gameDir.resolve("mods").resolve(MANAGED_LIST))

        /**
         * Removes the jars that the managed list names and the pack no longer wants. Only plain jar names are accepted, so an
         * edited list cannot make the launcher delete anything outside [modsDir]. A list that cannot be inspected throws
         * before anything is removed, so a sync cannot overwrite the list and forget the jars it names. A missing list
         * removes nothing. A listed name that may be the file of a jar the pack still wants is kept, even when its letter
         * case differs (see [isWantedJarUnderAnotherCase]).
         */
        internal fun removeUnlistedMods(modsDir: Path, managedList: Path, wantedNames: Set<String>, log: (String) -> Unit) {
            if (isRegularFileChecked(managedList)) {
                val entries = directoryEntryNames(modsDir)
                for (line in Files.readAllLines(managedList)) {
                    val name = line.trim()
                    if (name.isEmpty() || name in wantedNames) continue
                    if (!isSafeJarName(name)) {
                        log("Skipped an unexpected name in the mod list: $name")
                        continue
                    }
                    if (isWantedJarUnderAnotherCase(name, wantedNames, entries)) continue
                    if (Files.deleteIfExists(modsDir.resolve(name))) log("Removed a mod no longer in the pack: $name")
                }
            }
        }

        /**
         * True when [name] may be the file of a jar the pack still wants under a name that differs from it only in letter case,
         * so it must be kept. It is removed only when the folder lists both spellings as separate entries: then they are two
         * files, as on Linux or in a case-sensitive Windows folder. On Windows and in default macOS folders the two spellings
         * are one file, and the listing shows only one of them. The listing is used instead of [Files.isSameFile], because on
         * a case-sensitive Windows folder that call reports the two spellings as the same file.
         */
        private fun isWantedJarUnderAnotherCase(name: String, wantedNames: Set<String>, entries: Set<String>): Boolean =
            wantedNames.any { wanted ->
                wanted != name && wanted.equals(name, ignoreCase = true) && !(name in entries && wanted in entries)
            }

        /** The names of the entries in [modsDir], spelled as the folder stores them. */
        private fun directoryEntryNames(modsDir: Path): Set<String> =
            Files.newDirectoryStream(modsDir).use { stream -> stream.mapTo(HashSet()) { it.fileName.toString() } }

        /**
         * SHA-256 pins for the two Fabric libraries whose profile entries list no hash. Each value is the hash of the
         * jar that maven.fabricmc.net serves. The installer checks every download against these, so a different jar
         * stops the install.
         */
        private val PINNED_SHA256 = mapOf(
            "net.fabricmc:intermediary:1.21.1" to "6059157dfb4a536ec151697004f74f6004b7d346b289c2f89849e0e585aa36fa",
            "net.fabricmc:fabric-loader:0.20.1" to "d0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad",
        )

        /** group:artifact:version[:classifier][@extension] to the Maven repository path. */
        fun mavenPath(coordinates: String): String {
            val extension = coordinates.substringAfter('@', "jar")
            val parts = coordinates.substringBefore('@').split(":")
            require(parts.size >= 3) { "Bad Maven coordinates: $coordinates" }
            val (group, artifact, version) = Triple(parts[0], parts[1], parts[2])
            val classifier = parts.getOrNull(3)?.let { "-$it" } ?: ""
            return "${group.replace('.', '/')}/$artifact/$version/$artifact-$version$classifier.$extension"
        }

        private fun groupArtifact(coordinates: String): String {
            val parts = coordinates.split(":")
            return "${parts[0]}:${parts[1]}"
        }
    }
}
