package dev.lickity.launcher.modpack

import dev.lickity.launcher.io.deleteRecursively
import dev.lickity.launcher.io.isRegularFileChecked
import dev.lickity.launcher.io.writeAtomic
import dev.lickity.launcher.mods.LocalMods
import dev.lickity.launcher.pack.ModLoader
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** One file that an import put in a pack's game folder. [path] is relative to that folder, with forward slashes. */
@Serializable
data class PackFile(
    val path: String,
    val sha1: String,
    val optional: Boolean = false,
    /** The CurseForge project of a listed file. It stays the same when a new version of a mod has another file name. */
    val project: Long? = null,
    /**
     * False for a file from a CurseForge app folder that may be the player's own, such as a mod they added there. An update
     * from a zip never removes it, and the player may change it in the list of mods.
     */
    val fromPack: Boolean = true,
) {
    /** The jar's name without the ending that turns it off, or null if this is not a mod. */
    internal val modName: String?
        get() = path.removeSuffix(LocalMods.DISABLED_SUFFIX)
            .takeIf { it.startsWith("${InstalledPack.MODS}/") && it.endsWith(".jar", ignoreCase = true) }
            ?.removePrefix("${InstalledPack.MODS}/")
}

/** The launcher's record of an imported pack, kept in the pack's game folder. */
@Serializable
data class InstalledPack(
    val id: String,
    val name: String,
    val version: String,
    val minecraft: String,
    val loader: ModLoader,
    /** The loader version the pack was made for, which can be older than the one the launcher installs. */
    val loaderVersion: String,
    val recommendedMemoryMb: Int? = null,
    /** False while an import or a removal is changing the folder. A pack left like this must be imported again. */
    val complete: Boolean,
    /** The files of this version. In an incomplete record, also those of every import that stopped partway. */
    val files: List<PackFile>,
    /** Only in an incomplete record: the files of the last version that was fully installed. */
    val previous: List<PackFile> = emptyList(),
) {
    val label: String get() = if (version.isBlank()) name else "$name $version"

    /** The jars that belong to the pack, which the list of mods does not change. Optional mods are the player's choice. */
    fun managedNames(): Set<String> = files.filter { !it.optional && it.fromPack }.mapNotNullTo(LinkedHashSet()) { it.modName }

    internal companion object {
        const val MODS = "mods"
    }
}

/** The imported packs. Each has its own game folder in [root], so packs never share mods, worlds, or options. */
class ModpackStore(internal val root: Path) {
    private val json = Json { ignoreUnknownKeys = true }

    fun gameDir(id: String): Path {
        require(ID.matches(id)) { "Not a modpack folder name: $id" }
        return root.resolve(id)
    }

    /** The packs that were imported, sorted by name. A folder without a readable record is left out. */
    fun list(): List<InstalledPack> {
        if (!Files.isDirectory(root)) return emptyList()
        val ids = Files.list(root).use { stream -> stream.map { it.fileName.toString() }.toList() }
        return ids.filter(ID::matches).mapNotNull(::find).sortedBy { it.label.lowercase() }
    }

    /** The pack in the folder [id], or null if there is none or its record cannot be read. */
    fun find(id: String): InstalledPack? = try {
        read(id)
    } catch (ignored: IOException) {
        null
    } catch (ignored: PackException) {
        null
    }

    /** As [find], but a record that exists and cannot be read is an error, so an import never treats it as missing. */
    internal fun read(id: String): InstalledPack? {
        if (!ID.matches(id)) return null
        val record = gameDir(id).resolve(RECORD)
        if (!isRegularFileChecked(record)) return null
        val pack = try {
            json.decodeFromString(InstalledPack.serializer(), Files.readString(record))
        } catch (e: SerializationException) {
            throw PackException(
                "Lickity's record of the modpack in ${gameDir(id)} is damaged. Move that folder somewhere else, then import the " +
                    "pack again. Its worlds are in the folder's saves.",
                e,
            )
        }
        // The folder name is what the launcher goes by, so a copied folder is its own pack.
        return pack.copy(id = id)
    }

    internal fun write(pack: InstalledPack) {
        val text = json.encodeToString(InstalledPack.serializer(), pack)
        writeAtomic(gameDir(pack.id).resolve(RECORD), text.toByteArray(Charsets.UTF_8))
    }

    /** The folder for the pack called [name]: the one it already has, so importing it again updates it, or a free one. */
    internal fun idFor(name: String): String {
        list().firstOrNull { it.name == name }?.let { return it.id }
        val base = name.lowercase().replace(NOT_ID, "-").trim('-').take(ID_LENGTH).trim('-')
            // Also covers a pack named like a Windows device, such as "con".
            .let { if (PackPaths.isSafeName(it)) it else "modpack-$it".trim('-') }
        for (n in 1..MAX_SAME_ID) {
            val id = if (n == 1) base else "$base-$n"
            if (read(id) == null) return id
        }
        throw PackException("Too many imported modpacks have a name like $name. Remove one first.")
    }

    /** The pack's own mods that are not in its folder, neither on nor off. */
    fun missingMods(pack: InstalledPack): List<String> {
        val mods = gameDir(pack.id).resolve(InstalledPack.MODS)
        return pack.managedNames().filterNot { Files.exists(mods.resolve(it)) || Files.exists(mods.resolve(it + LocalMods.DISABLED_SUFFIX)) }
    }

    /**
     * Deletes the pack's files and its worlds. The caller holds the folder's claim, whose file stays open and so is left
     * for [deleteEmpty]. The record is marked incomplete first and deleted last. A removal that stops partway, for example at
     * a file that another program has open, so leaves a pack that cannot start, is still listed, and can be removed again.
     */
    internal fun deleteContents(id: String) {
        val dir = gameDir(id)
        find(id)?.let { write(it.copy(complete = false)) }
        val entries = Files.list(dir).use { it.toList() }
        entries.filter { it.fileName.toString() !in setOf(CLAIM, RECORD) }.forEach(::deleteRecursively)
        Files.deleteIfExists(dir.resolve(RECORD))
    }

    /** Removes the folder of a pack that has no files left, after its claim was released. Best effort. */
    internal fun deleteEmpty(id: String) {
        val dir = gameDir(id)
        runCatching {
            val onlyClaim = Files.list(dir).use { stream -> stream.allMatch { it.fileName.toString() == CLAIM } }
            if (onlyClaim) deleteRecursively(dir)
        }
    }

    private companion object {
        const val RECORD = ".lickity-pack.json"
        const val CLAIM = ".lickity-claim"
        const val ID_LENGTH = 40
        const val MAX_SAME_ID = 50
        val ID = Regex("^[a-z0-9][a-z0-9-]*$")
        val NOT_ID = Regex("[^a-z0-9]+")
    }
}
