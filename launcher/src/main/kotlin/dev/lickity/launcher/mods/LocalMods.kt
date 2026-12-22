package dev.lickity.launcher.mods

import dev.lickity.launcher.install.GameInstaller
import dev.lickity.launcher.io.isRegularFileChecked
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * The mods a player adds by hand. They live in the same mods folder as the pack mods, but the launcher never downloads,
 * updates or deletes them, and pack mods are never changed here.
 *
 * A disabled mod keeps its jar under a name ending in ".disabled", which Minecraft does not load.
 */
object LocalMods {
    const val DISABLED_SUFFIX = ".disabled"

    /** Larger than any mod in practice, and small enough that a bad file cannot fill the disk unnoticed. */
    private const val MAX_JAR_BYTES = 256L * 1024 * 1024

    /** One mod in mods/. [managed] mods come from the pack and cannot be changed here. */
    data class Entry(val fileName: String, val enabled: Boolean, val managed: Boolean)

    sealed interface Result {
        data class Done(val message: String) : Result
        data class Refused(val reason: String) : Result
    }

    /** Lists the jars in [modsDir], enabled and disabled, sorted by name. A missing folder lists nothing. */
    fun list(modsDir: Path, managedNames: Set<String>): List<Entry> {
        if (!Files.isDirectory(modsDir)) return emptyList()
        val names = Files.list(modsDir).use { stream -> stream.map { it.fileName.toString() }.toList() }
        return names
            .filter { it.endsWith(".jar") || it.endsWith(".jar$DISABLED_SUFFIX") }
            .map { name ->
                val enabled = name.endsWith(".jar")
                val jarName = name.removeSuffix(DISABLED_SUFFIX)
                Entry(name, enabled, managed = jarName in managedNames)
            }
            .sortedBy { it.fileName.lowercase() }
    }

    /**
     * Copies [source] into [modsDir] as a new local mod. It is refused unless it is a plain .jar file of a reasonable size,
     * a Fabric mod (it has fabric.mod.json), and does not reuse the name of a pack mod or another local mod.
     */
    fun add(source: Path, modsDir: Path, managedNames: Set<String>): Result {
        val name = source.fileName?.toString() ?: return Result.Refused("That file has no name.")
        if (!name.endsWith(".jar")) return Result.Refused("Choose a .jar file.")
        if (!GameInstaller.isSafeJarName(name)) {
            return Result.Refused("The file name can use only letters, numbers, dots, dashes, underscores and plus signs.")
        }
        if (name in managedNames) return Result.Refused("A pack mod already uses the name $name.")
        if (!isRegularFileChecked(source)) return Result.Refused("Choose a regular file, not a folder or link.")
        if (Files.size(source) > MAX_JAR_BYTES) return Result.Refused("That jar is larger than 256 MB.")
        if (!isFabricMod(source)) return Result.Refused("That jar is not a Fabric mod (it has no fabric.mod.json).")

        Files.createDirectories(modsDir)
        val target = modsDir.resolve(name)
        val disabled = modsDir.resolve(name + DISABLED_SUFFIX)
        if (Files.exists(target) || Files.exists(disabled)) {
            return Result.Refused("A mod named $name is already in the mods folder. Remove it first.")
        }
        val staging = Files.createTempFile(modsDir, ".import-", ".tmp")
        try {
            Files.copy(source, staging, StandardCopyOption.REPLACE_EXISTING)
            // No REPLACE_EXISTING: if another file appeared meanwhile, the move fails instead of overwriting it.
            Files.move(staging, target)
        } finally {
            Files.deleteIfExists(staging)
        }
        return Result.Done("Added $name.")
    }

    /** Turns a local mod on or off by renaming its jar. Pack mods are refused. */
    fun setEnabled(modsDir: Path, fileName: String, enabled: Boolean, managedNames: Set<String>): Result {
        val refusal = checkLocal(fileName, managedNames)
        if (refusal != null) return refusal
        val jarName = fileName.removeSuffix(DISABLED_SUFFIX)
        val from = modsDir.resolve(fileName)
        val to = modsDir.resolve(if (enabled) jarName else jarName + DISABLED_SUFFIX)
        if (!Files.exists(from)) return Result.Refused("$fileName is no longer in the mods folder.")
        if (from == to) return Result.Done("$jarName is already ${if (enabled) "on" else "off"}.")
        if (Files.exists(to)) return Result.Refused("A file named ${to.fileName} already exists.")
        Files.move(from, to)
        return Result.Done("${if (enabled) "Turned on" else "Turned off"} $jarName.")
    }

    /** Deletes a local mod's jar. Pack mods are refused. */
    fun remove(modsDir: Path, fileName: String, managedNames: Set<String>): Result {
        val refusal = checkLocal(fileName, managedNames)
        if (refusal != null) return refusal
        val path = modsDir.resolve(fileName)
        if (!Files.deleteIfExists(path)) return Result.Refused("$fileName is already gone.")
        return Result.Done("Removed ${fileName.removeSuffix(DISABLED_SUFFIX)}.")
    }

    /** Only names that [list] could return are touched: a bare jar name, not a pack mod. */
    private fun checkLocal(fileName: String, managedNames: Set<String>): Result.Refused? {
        val jarName = fileName.removeSuffix(DISABLED_SUFFIX)
        if (!GameInstaller.isSafeJarName(jarName)) return Result.Refused("That is not a mod file name.")
        if (jarName in managedNames) return Result.Refused("$jarName comes from the pack and cannot be changed here.")
        return null
    }

    private fun isFabricMod(jar: Path): Boolean = try {
        ZipFile(jar.toFile()).use { zip -> zip.getEntry("fabric.mod.json") != null }
    } catch (ignored: ZipException) {
        false
    } catch (ignored: IOException) {
        false
    }
}
