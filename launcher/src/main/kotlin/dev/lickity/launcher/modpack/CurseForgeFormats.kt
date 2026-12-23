package dev.lickity.launcher.modpack

import dev.lickity.launcher.pack.ModLoader
import dev.lickity.launcher.pack.PackManifest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Reads CurseForge's files. Fields the launcher does not use are ignored, and a null counts as "not given". */
internal val curseForgeJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** How CurseForge marks a SHA-1 in a list of hashes. The others are MD5, which the launcher does not use. */
internal const val CURSEFORGE_SHA1 = 1

/** manifest.json in a CurseForge modpack zip. It lists files by ID; the zip itself holds only the overrides. */
@Serializable
internal data class CurseForgeManifest(
    val minecraft: Minecraft,
    val manifestType: String = "",
    val name: String = "",
    val version: String = "",
    val files: List<FileRef> = emptyList(),
    /** The folder in the zip whose contents go into the game folder. */
    val overrides: String = "overrides",
) {
    @Serializable
    data class Minecraft(
        val version: String,
        val modLoaders: List<Loader> = emptyList(),
        val recommendedRam: Int? = null,
    )

    @Serializable
    data class Loader(val id: String, val primary: Boolean = false)

    @Serializable
    data class FileRef(val projectID: Long, val fileID: Long, val required: Boolean = true)

    fun loaderId(): String? = (minecraft.modLoaders.firstOrNull { it.primary } ?: minecraft.modLoaders.firstOrNull())?.id
}

/** minecraftinstance.json, which the CurseForge app keeps in the folder of each modpack it installed. */
@Serializable
internal data class CurseForgeInstance(
    val name: String = "",
    val gameVersion: String = "",
    val baseModLoader: BaseLoader? = null,
    /** The pack's own manifest. Null for a profile that the player put together by hand. */
    val manifest: PackInfo? = null,
    val installedAddons: List<Addon> = emptyList(),
) {
    @Serializable
    data class BaseLoader(val name: String = "")

    @Serializable
    data class PackInfo(val name: String = "", val version: String = "", val files: List<ProjectRef> = emptyList())

    @Serializable
    data class ProjectRef(val projectID: Long = 0)

    @Serializable
    data class Addon(
        val addonID: Long = 0,
        val fileNameOnDisk: String? = null,
        val installedFile: AddonFile? = null,
        val isModified: Boolean = false,
    ) {
        fun names(): List<String> = listOfNotNull(fileNameOnDisk, installedFile?.fileNameOnDisk, installedFile?.fileName)

        /** The SHA-1 the app recorded, unless the app says the player changed the file. */
        fun sha1(): String? = if (isModified) null else installedFile?.hashes?.firstOrNull { it.type == CURSEFORGE_SHA1 }?.value
    }

    @Serializable
    data class AddonFile(
        val fileName: String? = null,
        val fileNameOnDisk: String? = null,
        val hashes: List<AddonHash> = emptyList(),
    )

    @Serializable
    data class AddonHash(val type: Int = 0, val value: String = "")

    /** True if [addon] came with the pack. In a profile without a pack, all of them are what the player wants installed. */
    fun isFromPack(addon: Addon): Boolean {
        val listed = manifest?.files.orEmpty()
        return listed.isEmpty() || listed.any { it.projectID == addon.addonID }
    }
}

/** The mod loader a pack was made for. */
internal data class PackLoader(val loader: ModLoader, val version: String)

/**
 * Decides whether the launcher can run a pack. The launcher installs one checked version of each mod loader, so it runs a
 * pack made for that version or an earlier one of the same series, and refuses one that needs a newer version.
 */
internal object PackSupport {
    /** The loader named by [id], such as "neoforge-21.1.268". Throws a [PackException] if the launcher cannot run it. */
    fun check(
        minecraft: String,
        id: String?,
        bundled: (ModLoader) -> PackManifest = PackManifest::load,
    ): PackLoader {
        val wanted = parse(id)
        val own = bundled(wanted.loader)
        if (minecraft != own.minecraft) {
            throw PackException("This pack is for Minecraft $minecraft. Lickity runs only Minecraft ${own.minecraft}.")
        }
        checkVersion(wanted, own.loaderVersion)
        return wanted
    }

    private fun parse(id: String?): PackLoader {
        if (id.isNullOrBlank()) throw PackException("This pack does not name a mod loader, so Lickity cannot run it.")
        val loader = when (id.substringBefore('-').lowercase()) {
            "neoforge" -> ModLoader.NEOFORGE
            "fabric" -> ModLoader.FABRIC
            else -> throw PackException("This pack needs the mod loader $id. Lickity supports NeoForge and Fabric.")
        }
        // Fabric IDs can end in the Minecraft version, as in "fabric-0.16.9-1.21.1".
        return PackLoader(loader, id.substringAfter('-', "").substringBefore('-'))
    }

    private fun checkVersion(wanted: PackLoader, installed: String) {
        val name = wanted.loader.displayName
        val need = numbers(wanted.version)
            ?: throw PackException("This pack names an unknown $name version: ${wanted.version.ifEmpty { "none" }}.")
        val have = numbers(installed) ?: error("Bad bundled loader version: $installed")
        // NeoForge numbers its versions after Minecraft: 21.1.x is the series for 1.21.1.
        val sameSeries = wanted.loader != ModLoader.NEOFORGE || need.take(2) == have.take(2)
        if (!sameSeries) throw PackException("This pack needs $name ${wanted.version}. Lickity installs $name $installed.")
        if (compare(need, have) > 0) {
            throw PackException(
                "This pack needs $name ${wanted.version}, which is newer than the $installed that Lickity installs. " +
                    "Update Lickity, or use an earlier version of the pack.",
            )
        }
    }

    private fun numbers(version: String): List<Int>? =
        version.split('.').map { it.toIntOrNull() ?: return null }.takeIf { it.size >= 2 }

    private fun compare(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val order = (a.getOrNull(i) ?: 0).compareTo(b.getOrNull(i) ?: 0)
            if (order != 0) return order
        }
        return 0
    }
}
