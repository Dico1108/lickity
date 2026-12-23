package dev.lickity.launcher.mods

import dev.lickity.launcher.io.isRegularFileChecked
import dev.lickity.launcher.modpack.PackPaths
import dev.lickity.launcher.pack.ModLoader
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.jar.Manifest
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

    /** Upper bound on a .zip that is searched for mod jars. */
    private const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024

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
     * a mod for [loader], and does not reuse the name of a pack mod or another local mod.
     */
    fun add(source: Path, modsDir: Path, managedNames: Set<String>, loader: ModLoader): Result {
        val name = source.fileName?.toString() ?: return Result.Refused("That file has no name.")
        if (!name.endsWith(".jar")) return Result.Refused("Choose a .jar file.")
        if (!isSafeModName(name)) return Result.Refused("That file name has characters that cannot be used in a mods folder.")
        if (name in managedNames) return Result.Refused("A pack mod already uses the name $name.")
        if (!isRegularFileChecked(source)) return Result.Refused("Choose a regular file, not a folder or link.")
        if (Files.size(source) > MAX_JAR_BYTES) return Result.Refused("That jar is larger than 256 MB.")
        wrongLoader(source, loader)?.let { return Result.Refused(it) }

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

    /** Adds a .jar directly, or every mod jar inside a .zip. */
    fun addFile(source: Path, modsDir: Path, managedNames: Set<String>, loader: ModLoader): Result {
        val name = source.fileName?.toString() ?: return Result.Refused("That file has no name.")
        return if (name.endsWith(".zip", ignoreCase = true)) {
            addFromArchive(source, modsDir, managedNames, loader)
        } else {
            add(source, modsDir, managedNames, loader)
        }
    }

    /**
     * Adds the mod jars inside a .zip. Only jars at the top of the archive or directly in mods/ are considered; each one
     * goes through [add], so the same checks apply (right loader, safe name, no overwriting). Other files are ignored.
     * Modpack archives that only list mods to download contain no jars and are refused with an explanation.
     */
    private fun addFromArchive(source: Path, modsDir: Path, managedNames: Set<String>, loader: ModLoader): Result {
        if (!isRegularFileChecked(source)) return Result.Refused("Choose a regular file, not a folder or link.")
        if (Files.size(source) > MAX_ARCHIVE_BYTES) return Result.Refused("That zip is larger than 512 MB.")
        val work = Files.createTempDirectory("lickity-import-")
        val added = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        try {
            ZipFile(source.toFile()).use { zip ->
                val candidates = zip.entries().asSequence()
                    .filter { !it.isDirectory && isModJarEntry(it.name) }
                    .map { it.name }
                    .toList()
                if (candidates.isEmpty()) {
                    return Result.Refused(
                        "That zip has no mod .jar files. To import a CurseForge modpack, choose Add a modpack. Other modpack archives " +
                            "(.mrpack) usually list mods to download; download the individual .jar files.",
                    )
                }
                for (entryName in candidates) {
                    // The entry name is never used as a path; only the bare file name is, and add() checks it.
                    val baseName = entryName.substringAfterLast('/')
                    // Checked before unpacking too: on Windows a name with a backslash could lead out of the work folder.
                    if (!PackPaths.isSafeName(baseName)) {
                        skipped += "$baseName (its name cannot be used)"
                        continue
                    }
                    val extracted = work.resolve(baseName)
                    try {
                        val entry = zip.getEntry(entryName)
                        zip.getInputStream(entry).use { copyLimited(it, extracted, MAX_JAR_BYTES) }
                        when (val result = add(extracted, modsDir, managedNames, loader)) {
                            is Result.Done -> added += baseName
                            is Result.Refused -> skipped += "$baseName (${result.reason})"
                        }
                    } catch (e: IOException) {
                        skipped += "$baseName (could not be read)"
                    } finally {
                        Files.deleteIfExists(extracted)
                    }
                }
            }
        } catch (e: IOException) {
            return Result.Refused("Could not read that zip.")
        } finally {
            Files.deleteIfExists(work)
        }
        if (added.isEmpty()) return Result.Refused("No mods were added. " + skipped.joinToString("; "))
        val note = if (skipped.isEmpty()) "" else ". Skipped: ${skipped.joinToString("; ")}"
        return Result.Done("Added ${added.joinToString(", ")}$note")
    }

    /** True for "x.jar" at the top of the archive or "mods/x.jar". Nested folders are not searched. */
    private fun isModJarEntry(entryName: String): Boolean {
        if (!entryName.endsWith(".jar", ignoreCase = true)) return false
        val parts = entryName.split('/')
        return when (parts.size) {
            1 -> true
            2 -> parts[0] == "mods"
            else -> false
        }
    }

    /** Copies [input] to [target], failing if more than [limit] bytes arrive, so a zip cannot fill the disk. */
    private fun copyLimited(input: InputStream, target: Path, limit: Long) {
        var total = 0L
        Files.newOutputStream(target).use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > limit) throw IOException("Entry is larger than the limit.")
                out.write(buffer, 0, read)
            }
        }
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

    /** Mods from CurseForge often have spaces, brackets, or apostrophes in their names, so those are allowed. */
    private fun isSafeModName(name: String): Boolean = name.endsWith(".jar") && PackPaths.isSafeName(name)

    /** Only names that [list] could return are touched: a bare jar name, not a pack mod. */
    private fun checkLocal(fileName: String, managedNames: Set<String>): Result.Refused? {
        val jarName = fileName.removeSuffix(DISABLED_SUFFIX)
        if (!isSafeModName(jarName)) return Result.Refused("That is not a mod file name.")
        if (jarName in managedNames) return Result.Refused("$jarName comes from the pack and cannot be changed here.")
        return null
    }

    /** Why [jar] cannot be used with [loader], or null if it can. */
    private fun wrongLoader(jar: Path, loader: ModLoader): String? {
        val found = try {
            ZipFile(jar.toFile()).use(::loadersOf)
        } catch (ignored: IOException) {
            return "That jar could not be read. Download it again."
        }
        if (loader in found) return null
        val other = found.firstOrNull()
            ?: return "That jar is not a ${loader.displayName} mod (it has no ${loader.modMetadata})."
        return "That is a ${other.displayName} mod, and ${loader.displayName} is selected. Get the mod's ${loader.displayName} " +
            "version, or choose Lickity for ${other.displayName} in the list."
    }

    /** The loaders [jar] says it is for. Some mods ship one jar for both. */
    private fun loadersOf(jar: ZipFile): Set<ModLoader> {
        val found = ModLoader.entries.filterTo(LinkedHashSet()) { jar.getEntry(it.modMetadata) != null }
        // NeoForge also loads library jars that have no mod metadata and are marked in the manifest instead.
        if (ModLoader.NEOFORGE !in found && isMarkedForNeoForge(jar)) found += ModLoader.NEOFORGE
        return found
    }

    /** A manifest that Java cannot parse carries no usable mark. The jar can still be a mod, so that is not an error. */
    private fun isMarkedForNeoForge(jar: ZipFile): Boolean {
        val entry = jar.getEntry("META-INF/MANIFEST.MF") ?: return false
        val manifest = try {
            jar.getInputStream(entry).use { Manifest(it) }
        } catch (ignored: IOException) {
            return false
        }
        return manifest.mainAttributes.getValue("FMLModType") != null
    }
}
