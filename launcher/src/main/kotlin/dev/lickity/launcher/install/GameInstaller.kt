package dev.lickity.launcher.install

import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.mojang.AssetIndex
import dev.lickity.launcher.mojang.FabricProfile
import dev.lickity.launcher.mojang.Library
import dev.lickity.launcher.mojang.Rules
import dev.lickity.launcher.mojang.VersionJson
import dev.lickity.launcher.mojang.VersionManifest
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Http
import dev.lickity.launcher.pack.PackManifest
import dev.lickity.launcher.pack.PackMod
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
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
 * Installs Minecraft, Fabric, and the pack mods. Every download is checked against a hash from a
 * trusted manifest before it is used:
 *   - Mojang files: SHA-1 from Mojang's version metadata
 *   - Fabric libraries: SHA-512, SHA-256, or SHA-1 from the Fabric profile (strongest available)
 *   - Pack mods: SHA-512 from pack.json
 *
 * The Mojang and Fabric metadata documents are fetched over HTTPS from fixed hosts. Their
 * per-file hashes are then checked. Trust starts at those HTTPS hosts.
 */
class GameInstaller(
    private val pack: PackManifest,
    private val log: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mc = AppPaths.minecraftDir
    private val mcVersion = pack.minecraft

    fun install(settings: LauncherSettings): InstalledGame {
        val vanilla = installVanilla()
        val fabric = installFabric()
        val libraries = collectClasspath(vanilla, fabric)
        val clientJar = mc.resolve("versions").resolve(mcVersion).resolve("$mcVersion.jar")
        val natives = mc.resolve("natives").resolve(mcVersion)
        extractNatives(vanilla, natives)
        val assets = installAssets(vanilla)
        // Mods are not installed here. They are a separate, user-started step: see installMods().
        return InstalledGame(
            vanilla = vanilla,
            fabric = fabric,
            // Path is Iterable<Path> (its segments), so wrap the jar in a list before adding it.
            classpath = libraries + listOf(clientJar),
            natives = natives,
            assetsDir = assets,
            gameDir = AppPaths.gameDir,
        )
    }

    private fun installVanilla(): VersionJson {
        log("Checking Minecraft $mcVersion")
        val manifestResp = Http.get("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")
        if (manifestResp.status !in 200..299) throw IOException("Version manifest unavailable (HTTP ${manifestResp.status})")
        val manifest = json.decodeFromString(VersionManifest.serializer(), manifestResp.body)
        val entry = manifest.versions.firstOrNull { it.id == mcVersion }
            ?: throw IOException("Minecraft $mcVersion is not in Mojang's manifest")

        val versionFile = mc.resolve("versions").resolve(mcVersion).resolve("$mcVersion.json")
        Http.downloadVerified(entry.url, versionFile, ExpectedHash(HashAlgo.SHA1, entry.sha1))
        val version = json.decodeFromString(VersionJson.serializer(), Files.readString(versionFile))

        val client = version.downloads["client"] ?: throw IOException("No client download for $mcVersion")
        Http.downloadVerified(
            client.url,
            mc.resolve("versions").resolve(mcVersion).resolve("$mcVersion.jar"),
            ExpectedHash(HashAlgo.SHA1, client.sha1),
        )

        var count = 0
        for (lib in version.libraries) {
            if (!Rules.allowed(lib.rules)) continue
            val artifact = lib.downloads?.artifact ?: continue
            Http.downloadVerified(artifact.url, mc.resolve("libraries").resolve(artifact.path),
                ExpectedHash(HashAlgo.SHA1, artifact.sha1))
            count++
        }
        log("Libraries verified ($count)")
        return version
    }

    private fun installFabric(): FabricProfile {
        log("Checking Fabric ${pack.fabric}")
        val id = "fabric-loader-${pack.fabric}-$mcVersion"
        val url = "https://meta.fabricmc.net/v2/versions/loader/$mcVersion/${pack.fabric}/profile/json"
        val resp = Http.get(url)
        if (resp.status !in 200..299) throw IOException("Fabric profile unavailable (HTTP ${resp.status})")
        val profileFile = mc.resolve("versions").resolve(id).resolve("$id.json")
        Files.createDirectories(profileFile.parent)
        Files.writeString(profileFile, resp.body)
        val profile = json.decodeFromString(FabricProfile.serializer(), resp.body)

        for (lib in profile.libraries) {
            val base = lib.url ?: "https://maven.fabricmc.net/"
            val rel = mavenPath(lib.name)
            val expected = strongestHash(lib)
            Http.downloadVerified(base.trimEnd('/') + "/" + rel, mc.resolve("libraries").resolve(rel), expected)
        }
        return profile
    }

    /** Vanilla libraries first; Fabric's entries replace vanilla entries with the same group:artifact. */
    private fun collectClasspath(vanilla: VersionJson, fabric: FabricProfile): List<Path> {
        val byKey = LinkedHashMap<String, Path>()
        for (lib in vanilla.libraries) {
            if (!Rules.allowed(lib.rules)) continue
            if (isNativeOnly(lib)) continue
            val artifact = lib.downloads?.artifact ?: continue
            byKey[groupArtifact(lib.name)] = mc.resolve("libraries").resolve(artifact.path)
        }
        for (lib in fabric.libraries) {
            byKey[groupArtifact(lib.name)] = mc.resolve("libraries").resolve(mavenPath(lib.name))
        }
        return byKey.values.toList()
    }

    /** Extracts LWJGL native libraries into the natives folder, skipping META-INF. */
    private fun extractNatives(version: VersionJson, natives: Path) {
        Files.createDirectories(natives)
        for (lib in version.libraries) {
            if (!Rules.allowed(lib.rules) || !isNativeOnly(lib)) continue
            val artifact = lib.downloads?.artifact ?: continue
            val jar = mc.resolve("libraries").resolve(artifact.path)
            ZipInputStream(Files.newInputStream(jar)).use { zip ->
                generateSequence { zip.nextEntry }.forEach { entry ->
                    if (entry.isDirectory || entry.name.startsWith("META-INF/")) return@forEach
                    val out = natives.resolve(entry.name).normalize()
                    require(out.startsWith(natives.normalize())) { "Unsafe path in native jar: ${entry.name}" }
                    Files.createDirectories(out.parent)
                    Files.copy(zip, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    private fun installAssets(version: VersionJson): Path {
        val assetsDir = mc.resolve("assets")
        val indexFile = assetsDir.resolve("indexes").resolve("${version.assetIndex.id}.json")
        Http.downloadVerified(version.assetIndex.url, indexFile, ExpectedHash(HashAlgo.SHA1, version.assetIndex.sha1))
        val index = json.decodeFromString(AssetIndex.serializer(), Files.readString(indexFile))
        log("Checking ${index.objects.size} game assets")
        var done = 0
        for ((_, obj) in index.objects) {
            val prefix = obj.hash.substring(0, 2)
            val dest = assetsDir.resolve("objects").resolve(prefix).resolve(obj.hash)
            Http.downloadVerified(
                "https://resources.download.minecraft.net/$prefix/${obj.hash}",
                dest,
                ExpectedHash(HashAlgo.SHA1, obj.hash),
            )
            done++
            if (done % 500 == 0) log("Assets verified: $done / ${index.objects.size}")
        }
        return assetsDir
    }

    /**
     * Installs the pack's client mods into the instance. This is a separate step from installing
     * the game, and the user starts it on purpose: the result is a modded Minecraft. Optional mods
     * are installed only when the user has enabled them. Jars the launcher placed earlier and no
     * longer wants are removed. Jars the user added themselves are never touched.
     */
    fun installMods(settings: LauncherSettings) = syncMods(settings)


    private fun syncMods(settings: LauncherSettings) {
        val modsDir = AppPaths.gameDir.resolve("mods")
        Files.createDirectories(modsDir)
        val managedFile = modsDir.resolve(".lickity-managed")
        val wanted: List<PackMod> = pack.mods.filter { it.side != "server" && isEnabled(it, settings) }
        val wantedNames = wanted.map { it.filename }.toSet()

        if (Files.isRegularFile(managedFile)) {
            Files.readAllLines(managedFile).filter { it.isNotBlank() && it !in wantedNames }.forEach { stale ->
                Files.deleteIfExists(modsDir.resolve(stale))
                log("Removed mod no longer in the pack: $stale")
            }
        }
        for (mod in wanted) {
            log("Checking ${mod.name}")
            Http.downloadVerified(mod.url, modsDir.resolve(mod.filename), ExpectedHash(HashAlgo.SHA512, mod.sha512))
        }
        Files.write(managedFile, wantedNames.sorted())
    }

    private fun isEnabled(mod: PackMod, settings: LauncherSettings): Boolean = when {
        !mod.optional -> true
        mod.id == "sodium" -> settings.enableSodium
        mod.id == "entityculling" -> settings.enableEntityCulling
        else -> mod.defaultOn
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
        /** True once installMods() has run for this instance. */
        fun modsPresent(): Boolean = Files.isRegularFile(AppPaths.gameDir.resolve("mods").resolve(".lickity-managed"))

        /**
         * Hashes for libraries whose Fabric profile entry has none. Each value was taken from the
         * jar and checked against the SHA-1 that Fabric publishes next to it on maven.fabricmc.net.
         * Key: Maven coordinates. Value: SHA-256 of the jar.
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
