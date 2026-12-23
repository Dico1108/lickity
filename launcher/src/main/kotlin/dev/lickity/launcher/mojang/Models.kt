package dev.lickity.launcher.mojang

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Mojang's version manifest (version_manifest_v2.json). */
@Serializable
data class VersionManifest(val versions: List<VersionEntry>)

@Serializable
data class VersionEntry(val id: String, val url: String, val sha1: String)

/** A version's metadata JSON, as Mojang publishes it. Only the fields Lickity needs are modeled. */
@Serializable
data class VersionJson(
    val id: String,
    val mainClass: String,
    val assetIndex: AssetIndexRef,
    val assets: String,
    val downloads: Map<String, Download>,
    val libraries: List<Library> = emptyList(),
    val javaVersion: JavaVersionInfo? = null,
    val arguments: Arguments? = null,
)

@Serializable
data class Arguments(
    /** Entries are either plain strings or objects with "rules" and "value". Kept raw for rule evaluation. */
    val game: List<JsonElement> = emptyList(),
    val jvm: List<JsonElement> = emptyList(),
)

@Serializable
data class AssetIndexRef(val id: String, val url: String, val sha1: String, val size: Long = 0)

@Serializable
data class AssetIndex(val objects: Map<String, AssetObject>)

@Serializable
data class AssetObject(val hash: String, val size: Long)

@Serializable
data class Download(val sha1: String, val size: Long = 0, val url: String)

@Serializable
data class JavaVersionInfo(val component: String, val majorVersion: Int)

/**
 * A library entry. Mojang libraries carry [downloads]; Fabric libraries carry [url] plus hashes.
 * Both forms are handled by [LibraryResolver].
 */
@Serializable
data class Library(
    val name: String,
    val downloads: LibraryDownloads? = null,
    val rules: List<Rule>? = null,
    val natives: Map<String, String>? = null,
    val url: String? = null,
    val sha1: String? = null,
    val sha256: String? = null,
    val sha512: String? = null,
)

@Serializable
data class LibraryDownloads(val artifact: Artifact? = null)

@Serializable
data class Artifact(val path: String, val sha1: String, val size: Long = 0, val url: String)

@Serializable
data class Rule(
    val action: String,
    val os: OsRule? = null,
    val features: Map<String, Boolean>? = null,
)

@Serializable
data class OsRule(val name: String? = null, val arch: String? = null, val version: String? = null)

/**
 * What a mod loader adds to the vanilla version when the game starts: its own version name and main class, plus
 * arguments that follow Mojang's.
 */
data class LoaderProfile(
    val id: String,
    val mainClass: String,
    val arguments: Arguments = Arguments(),
)

/** The Fabric loader profile (meta.fabricmc.net), merged on top of the vanilla version. */
@Serializable
data class FabricProfile(
    val id: String,
    val inheritsFrom: String,
    val mainClass: String,
    val libraries: List<Library> = emptyList(),
)

/** The version file inside the NeoForge installer (version.json), merged on top of the vanilla version. */
@Serializable
data class NeoForgeVersion(
    val id: String,
    val inheritsFrom: String,
    val mainClass: String,
    val arguments: Arguments = Arguments(),
    val libraries: List<Library> = emptyList(),
)

/**
 * The steps the NeoForge installer runs (install_profile.json). [data] values are Maven coordinates in brackets,
 * literals in single quotes, or paths of files inside the installer.
 */
@Serializable
data class NeoForgeInstallProfile(
    val version: String,
    val minecraft: String,
    val data: Map<String, SidedValue> = emptyMap(),
    val processors: List<Processor> = emptyList(),
    val libraries: List<Library> = emptyList(),
) {
    @Serializable
    data class SidedValue(val client: String, val server: String)

    /** One step: a Java program from [libraries], run with [args]. No [sides] means every side. */
    @Serializable
    data class Processor(
        val jar: String,
        val classpath: List<String> = emptyList(),
        val args: List<String> = emptyList(),
        val sides: List<String>? = null,
    )
}
