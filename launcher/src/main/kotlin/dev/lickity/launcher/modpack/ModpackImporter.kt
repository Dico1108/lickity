package dev.lickity.launcher.modpack

import dev.lickity.launcher.install.Downloads
import dev.lickity.launcher.install.FileTask
import dev.lickity.launcher.io.deleteRecursively
import dev.lickity.launcher.io.deleteStaleStaging
import dev.lickity.launcher.io.isRegularFileChecked
import dev.lickity.launcher.io.listTree
import dev.lickity.launcher.io.moveWithRetry
import dev.lickity.launcher.io.syncTree
import dev.lickity.launcher.launch.GameLauncher
import dev.lickity.launcher.launch.LaunchClaim
import dev.lickity.launcher.mods.LocalMods
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Hashing
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** A file that the player has to download in the browser, because its author does not let other launchers do it. */
data class ManualFile(val fileName: String, val page: String?)

sealed interface ImportResult {
    /** [notes] are things the player should know about the import. */
    data class Installed(val pack: InstalledPack, val notes: List<String>) : ImportResult

    /** Nothing in the pack's folder was changed. The import can be run again once the player has these files. */
    data class NeedsFiles(val packName: String, val files: List<ManualFile>) : ImportResult
}

/**
 * Imports CurseForge modpacks that the player chose, each into its own game folder. There are two sources:
 *   - A folder that the CurseForge app installed. Its files are copied, and nothing is downloaded.
 *   - A modpack zip. It lists the mods by ID, so they are downloaded from CurseForge with the player's own API key.
 *
 * Mods are checked against the SHA-1 that CurseForge gives for them. Everything is collected outside the pack's folder
 * first, so a failed download changes nothing there. Importing a pack again updates it. The player's worlds, options, maps
 * and own mods stay, and so does a file they changed, unless the new version changes it too. Then theirs is kept in
 * [REPLACED_FOLDER].
 *
 * The caller holds the claim on the launcher's data folder, so only one import runs at a time.
 */
internal class ModpackImporter(
    private val store: ModpackStore,
    private val log: (String) -> Unit,
    private val limits: Limits = Limits(),
) {
    /** Bounds on what a zip may unpack to, so a damaged or hostile file cannot fill the disk. */
    class Limits(
        val entries: Int = 100_000,
        val fileBytes: Long = 1L shl 30,
        val totalBytes: Long = 4L shl 30,
    )

    /** A file that is ready to go into the pack's folder. [source] is moved there. */
    private class Item(val source: Path, val file: PackFile)

    private class PackInfo(
        val name: String,
        val version: String,
        val minecraft: String,
        val loader: PackLoader,
        val recommendedMemoryMb: Int? = null,
    )

    /** A file that the zip lists, with what CurseForge says about it. */
    private class Listed(
        val path: String,
        val remote: RemoteFile,
        val sha1: ExpectedHash,
        val optional: Boolean,
        val projectId: Long,
        val project: RemoteProject?,
    )

    /** Files that finished downloading, named by hash. They are kept when an import fails, so the next try goes on from there. */
    private val downloads: Path = store.root.resolve(".downloads")

    /**
     * Imports a modpack zip. [curseForge] is null when the player has no API key, which works only for a pack that lists no
     * files. Files the player had to download by hand are looked for in [searchFolders].
     */
    fun importZip(zipFile: Path, curseForge: CurseForge?, searchFolders: List<Path>): ImportResult {
        try {
            ZipFile(zipFile.toFile()).use { zip ->
                val manifest = readManifest(zip)
                val info = PackInfo(
                    name = cleanName(manifest.name),
                    version = cleanName(manifest.version, ""),
                    minecraft = manifest.minecraft.version,
                    loader = PackSupport.check(manifest.minecraft.version, manifest.loaderId()),
                    recommendedMemoryMb = manifest.minecraft.recommendedRam?.takeIf { it > 0 },
                )
                val id = store.idFor(info.name)
                refuseWhileRunning(id)
                val notes = mutableListOf<String>()
                val listed = if (manifest.files.isEmpty()) emptyList() else lookUp(manifest, curseForge ?: throw needsKey(manifest), notes)

                val missing = collect(listed, id, curseForge, searchFolders)
                if (missing.isNotEmpty()) return ImportResult.NeedsFiles(info.name, missing)

                return staged { staging ->
                    val items = LinkedHashMap<String, Item>()
                    for (file in listed) {
                        val packFile = PackFile(file.path, file.sha1.normalized, file.optional, file.projectId)
                        items[file.path.lowercase()] = Item(downloads.resolve(file.sha1.normalized), packFile)
                    }
                    // Unpacked second: where a pack brings its own copy of a listed file, that copy is the one it was tested with.
                    unpackOverrides(zip, manifest.overrides, staging, items)
                    install(id, info, items.values.toList(), notes, fromApp = false).also { discard(listed) }
                }
            }
        } catch (e: ZipException) {
            throw PackException("That file is not a zip, or it is damaged. Download it again.", e)
        }
    }

    /** Imports the folder of a pack that the CurseForge app installed. [instanceFile] is the minecraftinstance.json in it. */
    fun importAppFolder(instanceFile: Path): ImportResult {
        if (instanceFile.fileName?.toString() != INSTANCE_FILE || !isRegularFileChecked(instanceFile)) {
            throw PackException("Choose the file $INSTANCE_FILE in the pack's folder.")
        }
        if (Files.size(instanceFile) > MAX_INSTANCE_BYTES) throw PackException("That $INSTANCE_FILE is too large to read.")
        val instance = parse(Files.readAllBytes(instanceFile), CurseForgeInstance.serializer(), INSTANCE_FILE)
        val info = PackInfo(
            name = cleanName(instance.manifest?.name?.ifBlank { null } ?: instance.name),
            version = cleanName(instance.manifest?.version.orEmpty(), ""),
            minecraft = instance.gameVersion,
            loader = PackSupport.check(instance.gameVersion, instance.baseModLoader?.name),
        )
        val id = store.idFor(info.name)
        refuseWhileRunning(id)
        return staged { staging ->
            val notes = mutableListOf<String>()
            log("Copying ${info.name} from the CurseForge app")
            val items = copyAppFolder(instanceFile.toAbsolutePath().parent, staging, notes)
            checkAgainstApp(instance, items)
            install(id, info, withOwners(instance, items), notes, fromApp = true)
        }
    }

    /** Removes the files kept for imports that did not finish. */
    fun discardDownloads() = deleteRecursively(downloads)

    /** Removes the downloads of an import that is done. Those of another import that waits for files stay. Best effort. */
    private fun discard(listed: List<Listed>) {
        runCatching {
            listed.forEach { Files.deleteIfExists(downloads.resolve(it.sha1.normalized)) }
            if (Files.isDirectory(downloads) && Files.list(downloads).use { it.findAny().isEmpty }) Files.delete(downloads)
        }
    }

    private fun readManifest(zip: ZipFile): CurseForgeManifest {
        val entry = zip.getEntry("manifest.json")
            ?: throw PackException("That zip is not a CurseForge modpack: it has no manifest.json. A server pack does not work here.")
        val bytes = zip.getInputStream(entry).use { it.readNBytes(MAX_MANIFEST_BYTES + 1) }
        if (bytes.size > MAX_MANIFEST_BYTES) throw PackException("That zip's manifest.json is too large to read.")
        val manifest = parse(bytes, CurseForgeManifest.serializer(), "manifest.json")
        if (manifest.manifestType != "minecraftModpack") throw PackException("That zip is not a CurseForge Minecraft modpack.")
        return manifest
    }

    private fun <T> parse(bytes: ByteArray, serializer: KSerializer<T>, name: String): T = try {
        curseForgeJson.decodeFromString(serializer, String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"))
    } catch (e: SerializationException) {
        throw PackException("$name could not be read, so this pack cannot be imported.", e)
    }

    private fun needsKey(manifest: CurseForgeManifest) = PackException(
        "This zip lists ${manifest.files.size} mods to download from CurseForge, which needs an API key. Add your own key, or " +
            "install the pack in the CurseForge app and import its folder instead, which needs no key.",
    )

    /** Asks CurseForge about every listed file, and decides where each one goes. */
    private fun lookUp(manifest: CurseForgeManifest, curseForge: CurseForge, notes: MutableList<String>): List<Listed> {
        val wanted = manifest.files.distinctBy { it.fileID }
        log("Looking up ${wanted.size} files on CurseForge")
        val remote = curseForge.files(wanted.map { it.fileID }).associateBy { it.id }
        val gone = wanted.filter { it.fileID !in remote }
        if (gone.isNotEmpty()) {
            throw PackException(
                "CurseForge no longer has ${gone.size} of this pack's files, so it cannot be installed. Try a newer version of " +
                    "the pack. Missing project IDs: ${some(gone.map { it.projectID.toString() })}.",
            )
        }
        val projects = curseForge.projects(wanted.map { it.projectID }.distinct()).associateBy { it.id }

        val byPath = LinkedHashMap<String, Listed>()
        val skipped = mutableListOf<String>()
        for (ref in wanted) {
            val file = remote.getValue(ref.fileID)
            val project = projects[ref.projectID]
            val folder = folderFor(project?.classId, file.fileName)
            if (folder == null) {
                skipped += file.fileName
                continue
            }
            val path = PackPaths.checked("$folder/${file.fileName}")?.takeIf { it.count { c -> c == '/' } == 1 }
                ?: throw PackException("CurseForge lists a file whose name cannot be used: ${cleanName(file.fileName)}")
            val sha1 = file.sha1()?.let(::sha1OrNull)
                ?: throw PackException("CurseForge gives no SHA-1 for ${file.fileName}, so it cannot be checked.")
            val earlier = byPath.putIfAbsent(path.lowercase(), Listed(path, file, sha1, !ref.required, ref.projectID, project))
            if (earlier != null && earlier.sha1 != sha1) throw PackException("This pack lists two different files named ${file.fileName}.")
        }
        if (skipped.isNotEmpty()) notes += "Skipped files that are not mods, resource packs or shaders: ${some(skipped)}."
        return byPath.values.toList()
    }

    /** The game folder for a kind of CurseForge content, or null for a kind that has no fixed place, such as a world. */
    private fun folderFor(classId: Int?, fileName: String): String? = when (classId) {
        CLASS_MOD -> InstalledPack.MODS
        CLASS_RESOURCE_PACK -> "resourcepacks"
        CLASS_SHADER -> "shaderpacks"
        else -> InstalledPack.MODS.takeIf { fileName.endsWith(".jar", ignoreCase = true) }
    }

    /**
     * Gets every file in [listed] into [downloads]: from the pack's current folder, from [searchFolders], or from CurseForge.
     * Returns the files that only the player can download.
     */
    private fun collect(listed: List<Listed>, id: String, curseForge: CurseForge?, searchFolders: List<Path>): List<ManualFile> {
        if (listed.isEmpty()) return emptyList()
        Files.createDirectories(downloads)
        reuseInstalled(listed, id)
        val (open, blocked) = listed.filterNot(::isDownloaded)
            .partition { it.remote.downloadUrl != null && it.project?.allowModDistribution != false }
        findByHand(blocked, searchFolders)
        if (open.isNotEmpty()) {
            val tasks = open.map { FileTask(it.remote.downloadUrl!!, downloads.resolve(it.sha1.normalized), it.sha1) }
            log("Downloading ${tasks.size} files from CurseForge")
            Downloads.fetchAll(tasks, log, PROGRESS_EVERY) { t -> curseForge!!.download(t.url, t.dest, t.expected) }
        }
        return blocked.filterNot(::isDownloaded).map { ManualFile(it.remote.fileName, filePage(it)) }
    }

    private fun isDownloaded(file: Listed): Boolean = Hashing.matches(downloads.resolve(file.sha1.normalized), file.sha1)

    /** Copies the files that an update keeps from the installed pack, so they are not downloaded again. */
    private fun reuseInstalled(listed: List<Listed>, id: String) {
        val installed = store.read(id)?.files.orEmpty().groupBy { it.sha1 }
        for (file in listed) {
            if (isDownloaded(file)) continue
            // The player may have turned a mod on or off since, which changes its file name.
            val paths = installed[file.sha1.normalized].orEmpty().flatMap { f -> f.modName?.let(::bothForms) ?: listOf(f.path) }
            val copies = paths.mapNotNull { onDisk(store.gameDir(id), it) }
            copies.firstOrNull { keepIfMatching(it, file.sha1) }
        }
    }

    /** Looks for [blocked] files directly in [folders]. The size is compared first, so few files are read. */
    private fun findByHand(blocked: List<Listed>, folders: List<Path>) {
        if (blocked.isEmpty()) return
        val bySize = blocked.groupBy { it.remote.fileLength }
        for (folder in folders.filter { Files.isDirectory(it) }) {
            val files = Files.list(folder).use { stream -> stream.filter { Files.isRegularFile(it) }.toList() }
            for (path in files) {
                // A file that vanishes or cannot be read is not the one the player just downloaded.
                val candidates = runCatching { bySize[Files.size(path)] }.getOrNull() ?: continue
                candidates.filterNot(::isDownloaded).firstOrNull { runCatching { keepIfMatching(path, it.sha1) }.getOrDefault(false) }
            }
        }
    }

    /** Copies [source] into [downloads] if it has the content [expected] describes. The copy is what is checked. */
    private fun keepIfMatching(source: Path, expected: ExpectedHash): Boolean {
        val temp = Files.createTempFile(downloads, "copy-", ".part")
        try {
            val copied = Files.newInputStream(source).use { copyHashed(it, temp, Long.MAX_VALUE) }
            if (copied.sha1 != expected.normalized) return false
            moveWithRetry(temp, downloads.resolve(expected.normalized), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            return true
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** The page where the player can download [file], if CurseForge gave a page of its own site. */
    private fun filePage(file: Listed): String? {
        val site = file.project?.links?.websiteUrl ?: return null
        return "${site.trimEnd('/')}/files/${file.remote.id}".takeIf(::isCurseForgePage)
    }

    private fun unpackOverrides(zip: ZipFile, folder: String, staging: Path, items: MutableMap<String, Item>) {
        val prefix = folder.replace('\\', '/').trim('/') + "/"
        if (prefix == "/") throw PackException("That zip's manifest.json does not name its overrides folder.")
        var count = 0
        var total = 0L
        for (entry in zip.entries()) {
            val name = entry.name.replace('\\', '/')
            if (entry.isDirectory || name.endsWith('/') || !name.startsWith(prefix)) continue
            val path = PackPaths.checked(name.removePrefix(prefix))
                ?: throw PackException("This pack has a file with an unsafe name, so it was not imported: ${cleanName(name)}")
            // Logs are never part of a pack, and the launcher reads crash reports in the game folder.
            if ('/' !in path && isAppFile(path)) continue
            if (++count > limits.entries) throw PackException("This pack has too many files to import.")
            val target = staging.resolve("$count")
            val copied = zip.getInputStream(entry).use { copyHashed(it, target, minOf(limits.fileBytes, limits.totalBytes - total)) }
            total += copied.size
            items[path.lowercase()] = Item(target, PackFile(path, copied.sha1))
        }
        if (count > 0) log("Unpacked $count of the pack's own files")
    }

    /** Copies the pack's files out of a CurseForge app folder. Worlds, logs and the app's own files stay behind. */
    private fun copyAppFolder(folder: Path, staging: Path, notes: MutableList<String>): List<Item> {
        // The real location, so the check for links below sees only the links inside the pack's folder.
        val root = folder.toRealPath()
        val links = mutableListOf<String>()
        val found = listTree(
            root,
            enter = { it.parent != root || it.fileName.toString().lowercase() !in APP_FOLDERS_LEFT_OUT },
            onLink = { links += root.relativize(it).joinToString("/") },
        )
        val sources = found.filter {
            Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && !(it.parent == root && isAppFile(it.fileName.toString()))
        }
        if (links.isNotEmpty()) notes += "Skipped links to another place: ${some(links)}."
        if (sources.size > limits.entries) throw PackException("That folder has too many files to import.")

        val skipped = mutableListOf<String>()
        val items = ArrayList<Item>()
        for (source in sources) {
            val relative = root.relativize(source).joinToString("/")
            val path = PackPaths.checked(relative)
            if (path == null) {
                skipped += relative
                continue
            }
            val target = staging.resolve("${items.size}")
            val copied = Files.newInputStream(source).use { copyHashed(it, target, Long.MAX_VALUE) }
            items += Item(target, PackFile(path, copied.sha1))
            if (items.size % COPY_PROGRESS_EVERY == 0) log("Copied ${items.size} / ${sources.size} files")
        }
        if (skipped.isNotEmpty()) notes += "Skipped files with names Lickity cannot use: ${some(skipped)}."
        notes += "Worlds are not copied. They are still in the CurseForge app's folder."
        return items
    }

    /** Stops the import if the app lists mods that are missing or that differ from CurseForge's SHA-1. */
    private fun checkAgainstApp(instance: CurseForgeInstance, items: List<Item>) {
        val mods = items.filter { it.file.path.startsWith("${InstalledPack.MODS}/") }.associateBy {
            it.file.path.substringAfterLast('/').removeSuffix(LocalMods.DISABLED_SUFFIX).lowercase()
        }
        val missing = mutableListOf<String>()
        val changed = mutableListOf<String>()
        for (addon in instance.installedAddons) {
            val names = addon.names().map { it.removeSuffix(LocalMods.DISABLED_SUFFIX) }.filter { it.endsWith(".jar", ignoreCase = true) }
            if (names.isEmpty()) continue
            val item = names.firstNotNullOfOrNull { mods[it.lowercase()] }
            val expected = addon.sha1()?.let(::sha1OrNull)
            when {
                item == null -> missing += names.first()
                expected != null && expected.normalized != item.file.sha1 -> changed += names.first()
            }
        }
        if (missing.isNotEmpty()) {
            throw PackException(
                "${missing.size} mods that the CurseForge app lists are not in the folder: ${some(missing)}. Let the app finish " +
                    "installing the pack, or repair it there, then try again.",
            )
        }
        if (changed.isNotEmpty()) {
            throw PackException(
                "${changed.size} mods do not match CurseForge's checksum: ${some(changed)}. Repair the pack in the CurseForge " +
                    "app, then try again.",
            )
        }
    }

    /**
     * Marks which files of an app folder are the pack's. The app lists what it installed, and the pack's manifest says which
     * of those came with the pack. Scripts are the pack's too. For anything else the player may be the author.
     */
    private fun withOwners(instance: CurseForgeInstance, items: List<Item>): List<Item> {
        val addons = HashMap<String, CurseForgeInstance.Addon>()
        for (addon in instance.installedAddons) addon.names().forEach { addons[it.removeSuffix(LocalMods.DISABLED_SUFFIX).lowercase()] = addon }
        return items.map { item ->
            val path = item.file.path
            val folder = path.substringBefore('/').lowercase()
            val addon = if (folder in ADDON_FOLDERS && path.count { it == '/' } == 1) {
                addons[path.substringAfterLast('/').removeSuffix(LocalMods.DISABLED_SUFFIX).lowercase()]
            } else {
                null
            }
            val fromPack = if (addon != null) instance.isFromPack(addon) else folder in SCRIPT_FOLDERS
            Item(item.source, item.file.copy(project = addon?.addonID?.takeIf { it > 0 }, fromPack = fromPack))
        }
    }

    /** What the launcher knows about a pack's folder from before this import. */
    private class Earlier(val pack: InstalledPack?) {
        /** The files of the last version that was fully installed. */
        val base: List<PackFile> = pack?.let { if (it.complete) it.files else it.previous }.orEmpty()

        /** Also the files of imports that stopped partway. */
        val all: List<PackFile> = pack?.let { (it.files + it.previous).distinct() }.orEmpty()

        val isUnfinished: Boolean = pack?.complete == false

        private val baseByPath = base.groupBy { it.path.lowercase() }
        private val allByPath = all.groupBy { it.path.lowercase() }
        private val baseMods = base.mapNotNullTo(HashSet()) { it.modName }
        private val modSha1 = all.filter { it.modName != null }.groupBy({ it.modName }, { it.sha1 })

        /**
         * True if a file with the content [sha1] at [path] is what an import put there. A file that came along from the app's
         * folder may have been changed by the player there, so it counts only when the app's folder is imported again.
         */
        fun placed(path: String, sha1: String, fromApp: Boolean) =
            allByPath[path.lowercase()].orEmpty().any { it.sha1 == sha1 && (it.fromPack || fromApp) }

        fun baseHas(path: String, fromApp: Boolean) = baseByPath[path.lowercase()].orEmpty().any { it.fromPack || fromApp }
        fun baseHasSame(file: PackFile) = baseByPath[file.path.lowercase()].orEmpty().any { it.sha1 == file.sha1 }

        /** True if an import put the mod [copy] there. An import that stopped may have listed [mod] and never placed it. */
        fun placedMod(mod: String, copy: Path) = mod in baseMods || Hashing.hexOf(copy, HashAlgo.SHA1) in modSha1[mod].orEmpty()
    }

    /** Puts [items] into the pack's folder, and removes what an earlier version of the pack left there. */
    private fun install(id: String, info: PackInfo, items: List<Item>, notes: MutableList<String>, fromApp: Boolean): ImportResult {
        val dir = store.gameDir(id)
        val claim = LaunchClaim.tryAcquire(dir) ?: throw PackException(PACK_BUSY)
        var installed = false
        try {
            refuseWhileRunning(id)
            val earlier = Earlier(store.read(id))
            val choices = Choices(dir, earlier, items.map { it.file })
            val files = items.map { choices.placedAs(it.file) to it.source }
            val pack = InstalledPack(
                id, info.name, info.version, info.minecraft, info.loader.loader, info.loader.version,
                info.recommendedMemoryMb, complete = true, files = files.map { (file, _) -> file },
            )
            // Until the import ends, the record names both the old and the new files. If it stops partway, the pack does not
            // start, and the next import still knows every file it has to clean up.
            val unfinished = earlier.pack?.takeIf { !it.complete }?.files.orEmpty()
            log("Installing ${pack.label}")
            // On disk before anything is moved, so a power cut cannot leave empty files in a pack that is marked complete.
            files.mapTo(LinkedHashSet()) { (_, source) -> source }.forEach(::syncTree)
            store.write(pack.copy(complete = false, files = (pack.files + unfinished).distinct(), previous = earlier.base))
            val stayed = removeOldFiles(dir, earlier, pack, fromApp)
            val replaced = mutableListOf<String>()
            // One downloaded file can be listed under two names, so it is moved only the last time.
            val uses = files.groupingBy { (_, source) -> source }.eachCount().toMutableMap()
            for ((file, source) in files) {
                uses[source] = uses.getValue(source) - 1
                if (place(source, dir, file, earlier, fromApp, isLastUse = uses[source] == 0)) replaced += file.path
            }
            val ownMods = ownMods(dir, pack)
            if (ownMods.isNotEmpty()) {
                notes += "Kept mods that are not in this version of the pack: ${some(ownMods)}. If Minecraft does not start, turn " +
                    "them off in the pack's list of mods."
            }
            if (replaced.isNotEmpty()) {
                notes += "The new version replaced files that were changed on this computer: ${some(replaced)}. The changed copies " +
                    "are in ${dir.resolve(REPLACED_FOLDER)}."
            }
            // The mods that stayed are still on record, so a later version that has them itself replaces them.
            val done = pack.copy(files = pack.files + stayed)
            store.write(done)
            installed = true
            return ImportResult.Installed(done, notes)
        } finally {
            claim.release()
            if (!installed) store.deleteEmpty(id)
        }
    }

    /** Remembers which mods the player turned on or off, for the [new] files of a pack. */
    private inner class Choices(private val dir: Path, private val earlier: Earlier, new: List<PackFile>) {
        /** Mods that the new version has twice, on and off. Both keep the names they came with. */
        private val inBothForms = new.mapNotNull { it.modName }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

        /** Projects with several files here. Which of an earlier version's files each one replaces is not known. */
        private val ambiguous = new.filter { it.modName != null }.mapNotNull { it.project }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

        /**
         * Where [file] goes. A mod that the player may turn on and off stays as they left it, also when the new version of the
         * mod has another file name. A new optional mod starts turned off, as in the CurseForge app.
         */
        fun placedAs(file: PackFile): PackFile {
            val name = file.modName ?: return file
            if ((!file.optional && file.fromPack) || name in inBothForms) return file
            val same = earlier.all.filter { it.modName == name }
            val renamed = earlier.all.filter { it.modName != null && it.project != null && it.project == file.project && it.project !in ambiguous }
            val isOn = isOn(listOf(name))
                ?: (if (same.isEmpty()) isOn(renamed.mapNotNull { it.modName }) else null)
                // An import that stopped after it removed the old copy has already recorded the choice.
                ?: (same + renamed).firstOrNull()?.takeIf { earlier.isUnfinished }?.let { !it.path.endsWith(LocalMods.DISABLED_SUFFIX) }
                ?: (!file.optional && !file.path.endsWith(LocalMods.DISABLED_SUFFIX))
            val (on, off) = bothForms(name)
            return file.copy(path = if (isOn) on else off)
        }

        /** Whether one of the mods [names] is on, or null if none is in the folder. */
        private fun isOn(names: List<String>): Boolean? = when {
            names.any { onDisk(dir, bothForms(it)[0]) != null } -> true
            names.any { onDisk(dir, bothForms(it)[1]) != null } -> false
            else -> null
        }
    }

    /** The paths of the mod [name], turned on and turned off. */
    private fun bothForms(name: String): List<String> =
        listOf("${InstalledPack.MODS}/$name", "${InstalledPack.MODS}/$name${LocalMods.DISABLED_SUFFIX}")

    /**
     * Removes the files of earlier versions that the [new] one does not have. An old mod goes, on or off. Any other file goes
     * only if it is unchanged. Files that may be the player's own stay, unless they came from the same app folder, which no
     * longer has them, or the pack now has that mod itself. Returns the mods that stayed, as they are in the folder now.
     */
    private fun removeOldFiles(dir: Path, earlier: Earlier, new: InstalledPack, fromApp: Boolean): List<PackFile> {
        val kept = new.files.mapTo(HashSet()) { it.path }
        val newMods = new.files.mapNotNullTo(HashSet()) { it.modName }
        val projects = new.files.mapNotNullTo(HashSet()) { it.project }
        val stayed = LinkedHashMap<String, PackFile>()
        for (file in earlier.all) {
            val mayGo = file.fromPack || fromApp || file.project in projects
            val mod = file.modName
            if (mod != null) {
                val copies = bothForms(mod).filter { it !in kept && onDisk(dir, it) != null }
                // A mod that is still in the pack must not be there twice, on and off.
                if (mayGo || mod in newMods) {
                    copies.filter { earlier.placedMod(mod, dir.resolve(it)) }.forEach { remove(dir, it) }
                } else {
                    copies.forEach { stayed[it] = file.copy(path = it) }
                }
            } else if (mayGo && file.path !in kept && !isPlayerFile(file.path)) {
                if (onDisk(dir, file.path)?.let { hasSha1(it, file.sha1) } == true) remove(dir, file.path)
            }
        }
        return stayed.values.filter { onDisk(dir, it.path) != null }
    }

    /** Deletes one old file, and the folders that it leaves empty. The new version may have a file with such a folder's name. */
    private fun remove(dir: Path, path: String) {
        val file = dir.resolve(path)
        Files.deleteIfExists(file)
        var folder = file.parent
        while (folder != dir && Files.isDirectory(folder) && Files.list(folder).use { it.findAny().isEmpty }) {
            Files.delete(folder)
            folder = folder.parent
        }
    }

    /** The jars in the folder that are turned on and are not in [pack]. */
    private fun ownMods(dir: Path, pack: InstalledPack): List<String> {
        val folder = dir.resolve(InstalledPack.MODS)
        if (!Files.isDirectory(folder)) return emptyList()
        val listed = pack.files.mapNotNullTo(HashSet()) { it.modName?.lowercase() }
        val names = Files.list(folder).use { stream -> stream.map { it.fileName.toString() }.toList() }
        return names.filter { it.endsWith(".jar", ignoreCase = true) && it.lowercase() !in listed }.sorted()
    }

    /**
     * Puts one file in its place, unless the player's copy there should stay. Returns true if a copy that the player or a mod
     * had changed was replaced, and so moved to [REPLACED_FOLDER].
     */
    private fun place(source: Path, dir: Path, file: PackFile, earlier: Earlier, fromApp: Boolean, isLastUse: Boolean): Boolean {
        val target = dir.resolve(file.path)
        var isReplaced = false
        if (Files.isRegularFile(target)) {
            // The pack supplies a first copy of such a file. From then on it is the player's.
            if (isPlayerFile(file.path)) return false
            val current = Hashing.hexOf(target, HashAlgo.SHA1)
            if (current == file.sha1) return false
            val isMod = file.modName != null
            // A jar of the installed version that now differs is damaged, so the good copy replaces it.
            val isOurs = earlier.placed(file.path, current, fromApp) || (isMod && earlier.baseHas(file.path, fromApp))
            // The pack did not change this file since the last import, so the player's version of it stays.
            if (!isOurs && !isMod && earlier.baseHasSame(file)) return false
            if (!isOurs) {
                val backup = dir.resolve(REPLACED_FOLDER).resolve(file.path)
                Files.createDirectories(backup.parent)
                moveWithRetry(target, backup, StandardCopyOption.REPLACE_EXISTING)
                isReplaced = true
            }
        }
        Files.createDirectories(target.parent)
        if (isLastUse) {
            moveWithRetry(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } else {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
            syncTree(target)
        }
        return isReplaced
    }

    /** The file that a pack's record calls [path], if it is there. The record is a file on disk, so its paths are checked again. */
    private fun onDisk(dir: Path, path: String): Path? =
        PackPaths.checked(path)?.let(dir::resolve)?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }

    private fun hasSha1(path: Path, sha1: String): Boolean = sha1OrNull(sha1)?.let { Hashing.matches(path, it) } ?: false

    private fun refuseWhileRunning(id: String) {
        if (GameLauncher.isGameRunning(store.gameDir(id))) {
            throw PackException("Minecraft is running from this modpack's folder. Close it, then try again.")
        }
    }

    /** Runs [work] with an empty folder next to the packs, so finished files can be moved instead of copied. */
    private fun <T> staged(work: (Path) -> T): T {
        Files.createDirectories(store.root)
        deleteStaleStaging(store.root, STAGING_PREFIX)
        val staging = Files.createTempDirectory(store.root, STAGING_PREFIX)
        try {
            return work(staging)
        } finally {
            // A leftover folder is removed by a later import, so a failed removal cannot hide the real error.
            runCatching { deleteRecursively(staging) }
        }
    }

    private class Copied(val sha1: String, val size: Long)

    /** Copies [input] to [target] and hashes it on the way. Fails once more than [limit] bytes arrive. */
    private fun copyHashed(input: InputStream, target: Path, limit: Long): Copied {
        val digest = MessageDigest.getInstance(HashAlgo.SHA1.jcaName)
        var size = 0L
        Files.newOutputStream(target).use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                size += read
                if (size > limit) throw PackException("This pack unpacks to more than Lickity allows, so it was not imported.")
                digest.update(buffer, 0, read)
                out.write(buffer, 0, read)
            }
        }
        return Copied(HexFormat.of().formatHex(digest.digest()), size)
    }

    companion object {
        const val INSTANCE_FILE = "minecraftinstance.json"
        const val PACK_BUSY = "Another Lickity window is busy with this modpack. Wait a moment, then try again."

        /** Holds the last changed copy of each file that an update replaced. A pack cannot write here (see [PackPaths]). */
        const val REPLACED_FOLDER = ".lickity-replaced"

        private const val STAGING_PREFIX = ".staging-"
        private const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024
        private const val MAX_INSTANCE_BYTES = 256L * 1024 * 1024
        private const val PROGRESS_EVERY = 25
        private const val COPY_PROGRESS_EVERY = 500
        private const val NAME_LENGTH = 80
        private const val NAMES_SHOWN = 5

        /** CurseForge's IDs for kinds of Minecraft content. */
        private const val CLASS_MOD = 6
        private const val CLASS_RESOURCE_PACK = 12
        private const val CLASS_SHADER = 6552

        /** Folders at the top of a CurseForge app folder that belong to the player or the app, not to the pack. */
        private val APP_FOLDERS_LEFT_OUT =
            setOf("saves", "logs", "crash-reports", "screenshots", "downloads", "backups", ".curseclient", ".mixin.out", ".fabric")

        /** The player's own files. A pack may supply a first copy, and never replaces or removes one that is there. */
        private val PLAYER_FILES =
            setOf("options.txt", "optionsof.txt", "optionsshaders.txt", "servers.dat", "command_history.txt", "hotbar.nbt")

        /** Worlds, screenshots, building plans, and the maps and waypoints of the common map mods (FTB Chunks uses local). */
        private val PLAYER_FOLDERS = setOf(
            "saves", "screenshots", "schematics", "journeymap", "xaero", "xaerowaypoints", "xaeroworldmap", "voxelmap", "local",
        )

        /** JEI's bookmarks for each world and server. */
        private const val JEI_WORLDS = "config/jei/world/"

        /** Where the CurseForge app puts the files it lists. */
        private val ADDON_FOLDERS = setOf(InstalledPack.MODS, "resourcepacks", "shaderpacks")

        /** Folders that a pack's author writes. An old script left behind by an update can break the new version. */
        private val SCRIPT_FOLDERS = setOf("kubejs", "defaultconfigs", "scripts")

        private fun isPlayerFile(path: String): Boolean {
            val lower = path.lowercase()
            return lower in PLAYER_FILES || lower.substringBefore('/') in PLAYER_FOLDERS || lower.startsWith(JEI_WORLDS)
        }

        /** True for a file at the top of a game folder that the app or the game wrote, such as a log or a crash report. */
        private fun isAppFile(name: String): Boolean {
            val lower = name.lowercase()
            return lower == INSTANCE_FILE || lower.endsWith(".log") || lower.startsWith("hs_err_pid") || lower.startsWith("replay_pid")
        }

        private fun sha1OrNull(hex: String): ExpectedHash? = try {
            ExpectedHash(HashAlgo.SHA1, hex.lowercase())
        } catch (ignored: IllegalArgumentException) {
            null
        }

        /** A name from a pack, made fit to show on one line. */
        private fun cleanName(name: String, fallback: String = "Modpack"): String =
            name.filterNot { it.isISOControl() }.trim().take(NAME_LENGTH).trim().ifEmpty { fallback }

        private fun some(names: List<String>): String {
            val shown = names.take(NAMES_SHOWN).joinToString(", ") { cleanName(it) }
            return if (names.size > NAMES_SHOWN) "$shown and ${names.size - NAMES_SHOWN} more" else shown
        }

        /** True for a page on CurseForge's own site. Only such a page is opened in the player's browser. */
        fun isCurseForgePage(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            return uri.scheme == "https" && uri.userInfo == null && (uri.host == "www.curseforge.com" || uri.host == "curseforge.com")
        }
    }
}
