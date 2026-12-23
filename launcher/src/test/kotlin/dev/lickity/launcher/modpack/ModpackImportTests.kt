package dev.lickity.launcher.modpack

import dev.lickity.launcher.io.deleteRecursively
import dev.lickity.launcher.launch.LaunchClaim
import dev.lickity.launcher.mods.LocalMods
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Hashing
import dev.lickity.launcher.pack.ModLoader
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModpackImportTests {
    private val work = createTempDirectory("modpack-import")
    private val store = ModpackStore(work.resolve("modpacks"))
    private val importer = ModpackImporter(store, {})
    private val curseForge = FakeCurseForge()

    @AfterTest
    fun cleanUp() = deleteRecursively(work)

    private fun sha1(text: String) = Hashing.hexOf(text.toByteArray(), HashAlgo.SHA1)

    /** CurseForge with files whose content is known. A file with no address is one that only the player can download. */
    private inner class FakeCurseForge : CurseForge {
        val files = HashMap<Long, RemoteFile>()
        val projects = HashMap<Long, RemoteProject>()
        val content = HashMap<String, String>()
        val downloaded = ConcurrentLinkedQueue<String>()
        var failOn: String? = null

        fun add(id: Long, name: String, text: String, blocked: Boolean = false, classId: Int = 6) {
            val url = "https://edge.forgecdn.net/$name"
            content[url] = text
            files[id] = RemoteFile(id, id, name, text.length.toLong(), listOf(RemoteFile.Hash(sha1(text), 1)), url.takeUnless { blocked })
            val site = "https://www.curseforge.com/minecraft/mc-mods/project-$id"
            projects[id] = RemoteProject(id, name, classId, !blocked, RemoteProject.Links(site))
        }

        override fun files(ids: List<Long>) = ids.mapNotNull(files::get)
        override fun projects(ids: List<Long>) = ids.mapNotNull(projects::get)
        override fun download(url: String, dest: Path, expected: ExpectedHash) {
            if (url.endsWith(failOn ?: "\u0000")) throw IOException("connection lost")
            downloaded += url.substringAfterLast('/')
            Files.writeString(dest, content.getValue(url))
        }
    }

    private fun packZip(
        ids: List<Long>,
        overrides: Map<String, String> = emptyMap(),
        optional: Set<Long> = emptySet(),
        version: String = "1.0",
        loader: String = "neoforge-21.1.268",
        name: String = "Test Pack",
    ): Path {
        val files = ids.joinToString { """{"projectID":$it,"fileID":$it,"required":${it !in optional}}""" }
        val manifest = """{"minecraft":{"version":"1.21.1","modLoaders":[{"id":"$loader","primary":true}],"recommendedRam":8192},
            "manifestType":"minecraftModpack","manifestVersion":1,"name":"$name","version":"$version","author":"x",
            "files":[$files],"overrides":"overrides"}"""
        return zip(mapOf("manifest.json" to manifest, "modlist.html" to "<ul/>") + overrides.mapKeys { "overrides/${it.key}" })
    }

    private fun zip(entries: Map<String, String>): Path {
        val path = Files.createTempFile(work, "pack", ".zip")
        ZipOutputStream(Files.newOutputStream(path)).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return path
    }

    private fun importZip(zip: Path, from: CurseForge? = curseForge, folders: List<Path> = emptyList()): InstalledPack =
        assertIs<ImportResult.Installed>(importer.importZip(zip, from, folders)).pack

    private fun refusal(action: () -> Unit): String = assertFailsWith<PackException> { action() }.message

    private fun InstalledPack.file(path: String): Path = store.gameDir(id).resolve(path)

    /** Nothing but finished packs, and downloads kept for the next try, may be left in the folder of all packs. */
    private fun leftovers(): List<String> =
        if (!store.root.exists()) emptyList() else Files.list(store.root).use { s -> s.map { it.fileName.toString() }.toList() }

    @Test
    fun aZipIsInstalledIntoItsOwnFolder() {
        curseForge.add(1, "L_Ender's Cataclysm [1.21.1].jar", "cataclysm")
        curseForge.add(2, "pack.zip", "textures", classId = 12)
        curseForge.add(3, "shader.zip", "shader", classId = 6552)
        val pack = importZip(packZip(listOf(1, 2, 3), mapOf("config/a.toml" to "a=1", "kubejs/server/x.js" to "x")))

        assertEquals("test-pack", pack.id)
        assertEquals("Test Pack 1.0", pack.label)
        assertEquals(ModLoader.NEOFORGE, pack.loader)
        assertEquals(8192, pack.recommendedMemoryMb)
        assertEquals("cataclysm", pack.file("mods/L_Ender's Cataclysm [1.21.1].jar").readText())
        assertEquals("textures", pack.file("resourcepacks/pack.zip").readText())
        assertEquals("shader", pack.file("shaderpacks/shader.zip").readText())
        assertEquals("a=1", pack.file("config/a.toml").readText())
        assertEquals("x", pack.file("kubejs/server/x.js").readText())
        assertFalse(pack.file("modlist.html").exists())
        assertEquals(setOf("L_Ender's Cataclysm [1.21.1].jar"), pack.managedNames())
        assertEquals(listOf(pack), store.list())
        assertEquals(listOf("test-pack"), leftovers())
        assertTrue(store.missingMods(pack).isEmpty())
    }

    @Test
    fun aFabricPackIsInstalledToo() {
        curseForge.add(1, "a.jar", "a")
        val pack = importZip(packZip(listOf(1), loader = "fabric-0.16.9"))
        assertEquals(ModLoader.FABRIC, pack.loader)
        assertEquals("0.16.9", pack.loaderVersion)
    }

    @Test
    fun withoutAKeyOnlyAPackThatListsNoFilesWorks() {
        assertTrue("API key" in refusal { importZip(packZip(listOf(1)), from = null) })
        assertTrue(leftovers().isEmpty())
        assertTrue(importZip(packZip(emptyList(), mapOf("mods/own.jar" to "own")), from = null).file("mods/own.jar").exists())
    }

    @Test
    fun filesTheAuthorBlocksAreAskedForAndThenFound() {
        curseForge.add(1, "open.jar", "open")
        curseForge.add(2, "blocked.jar", "blocked", blocked = true)
        // CurseForge can give an address although the author said no. The author's choice counts.
        curseForge.add(3, "blocked2.jar", "blocked2")
        curseForge.projects[3] = curseForge.projects.getValue(3).copy(allowModDistribution = false)
        val zip = packZip(listOf(1, 2, 3))
        val downloads = Files.createDirectories(work.resolve("Downloads"))

        val waiting = assertIs<ImportResult.NeedsFiles>(importer.importZip(zip, curseForge, listOf(downloads)))
        assertEquals(listOf("blocked.jar", "blocked2.jar"), waiting.files.map { it.fileName })
        assertEquals("https://www.curseforge.com/minecraft/mc-mods/project-2/files/2", waiting.files[0].page)
        assertEquals(listOf("open.jar"), curseForge.downloaded.toList())
        assertTrue(store.list().isEmpty())

        // The browser may rename a file, so it is known by its content. One with the right size and wrong content is not used.
        downloads.resolve("blocked (1).jar").writeText("blocked")
        downloads.resolve("blocked2.jar").writeText("BLOCKED2")
        val still = assertIs<ImportResult.NeedsFiles>(importer.importZip(zip, curseForge, listOf(downloads)))
        assertEquals(listOf("blocked2.jar"), still.files.map { it.fileName })

        downloads.resolve("x.jar").writeText("blocked2")
        val pack = importZip(zip, folders = listOf(downloads))
        assertEquals("blocked", pack.file("mods/blocked.jar").readText())
        assertEquals("blocked2", pack.file("mods/blocked2.jar").readText())
        assertTrue(downloads.resolve("x.jar").exists(), "the player's own download is copied, not moved")
        assertEquals(listOf("open.jar"), curseForge.downloaded.toList(), "nothing is downloaded twice")
    }

    @Test
    fun aFailedDownloadChangesNothingAndTheNextTryGoesOn() {
        curseForge.add(1, "a.jar", "a")
        val first = importZip(packZip(listOf(1), mapOf("config/a.toml" to "old")))
        curseForge.add(2, "b.jar", "b")
        curseForge.add(3, "c.jar", "c")
        curseForge.failOn = "c.jar"
        val update = packZip(listOf(2, 3), mapOf("config/a.toml" to "new"), version = "2.0")
        assertFailsWith<IOException> { importer.importZip(update, curseForge, emptyList()) }
        assertEquals(listOf(first), store.list())
        assertEquals("a", first.file("mods/a.jar").readText())
        assertEquals("old", first.file("config/a.toml").readText())

        curseForge.failOn = null
        assertEquals("2.0", importZip(update).version)
        assertEquals(1, curseForge.downloaded.count { it == "b.jar" })
    }

    @Test
    fun anUpdateReplacesThePacksFilesAndKeepsThePlayers() {
        curseForge.add(1, "same.jar", "same")
        curseForge.add(2, "old-1.jar", "old")
        curseForge.add(3, "new-2.jar", "new")
        val pack = importZip(
            packZip(listOf(1, 2), mapOf("options.txt" to "pack", "config/gone.toml" to "g", "config/edited.toml" to "e", "config/b.toml" to "1")),
        )
        pack.file("options.txt").writeText("player")
        pack.file("config/edited.toml").writeText("changed")
        pack.file("mods/my own mod.jar").writeText("mine")
        Files.createDirectories(pack.file("saves/World"))
        pack.file("saves/World/level.dat").writeText("world")
        // The player turned an old mod off by hand. It must not stay behind next to its new version.
        Files.move(pack.file("mods/old-1.jar"), pack.file("mods/old-1.jar.disabled"))

        val updated = importZip(packZip(listOf(1, 3), mapOf("options.txt" to "pack2", "config/b.toml" to "2"), version = "2.0"))
        assertEquals(pack.id, updated.id)
        assertEquals("player", updated.file("options.txt").readText())
        assertEquals("world", updated.file("saves/World/level.dat").readText())
        assertEquals("mine", updated.file("mods/my own mod.jar").readText())
        assertEquals("changed", updated.file("config/edited.toml").readText())
        assertEquals("2", updated.file("config/b.toml").readText())
        assertFalse(updated.file("config/gone.toml").exists())
        assertFalse(updated.file("mods/old-1.jar").exists())
        assertFalse(updated.file("mods/old-1.jar.disabled").exists())
        assertEquals("new", updated.file("mods/new-2.jar").readText())
        assertEquals(1, curseForge.downloaded.count { it == "same.jar" }, "an unchanged mod is not downloaded again")
        assertEquals(1, store.list().size)
    }

    @Test
    fun optionalModsStartOffAndStayThePlayersChoice() {
        curseForge.add(1, "main.jar", "main")
        curseForge.add(2, "extra mod.jar", "extra")
        val zip = packZip(listOf(1, 2), optional = setOf(2))
        val pack = importZip(zip)
        val mods = pack.file("mods")
        assertTrue(pack.file("mods/extra mod.jar.disabled").exists())
        assertIs<LocalMods.Result.Refused>(LocalMods.setEnabled(mods, "main.jar", false, pack.managedNames()))
        assertIs<LocalMods.Result.Done>(LocalMods.setEnabled(mods, "extra mod.jar.disabled", true, pack.managedNames()))

        val again = importZip(zip)
        assertTrue(again.file("mods/extra mod.jar").exists(), "a mod the player turned on stays on")
        assertFalse(again.file("mods/extra mod.jar.disabled").exists())
    }

    @Test
    fun aZipCannotWriteOutsideThePacksFolder() {
        for (name in listOf("../evil.txt", "config/../../evil.txt", "..\\evil.txt", "C:/evil.txt", ".lickity-pack.json", "mods/.lickity-managed")) {
            assertTrue("unsafe name" in refusal { importZip(packZip(emptyList(), mapOf(name to "x"))) }, name)
        }
        curseForge.add(1, "../../evil.jar", "x")
        assertTrue("cannot be used" in refusal { importZip(packZip(listOf(1))) })
        curseForge.add(1, "sub/evil.jar", "x")
        assertTrue("cannot be used" in refusal { importZip(packZip(listOf(1))) })
        assertTrue(store.list().isEmpty())
        assertFalse(work.resolve("evil.txt").exists() || store.root.resolve("evil.txt").exists())
    }

    @Test
    fun aZipThatUnpacksToTooMuchIsRefused() {
        val small = ModpackImporter(store, {}, ModpackImporter.Limits(entries = 2, fileBytes = 10, totalBytes = 15))
        fun refused(files: Map<String, String>) = refusal { small.importZip(packZip(emptyList(), files), null, emptyList()) }
        assertTrue("more than" in refused(mapOf("a" to "x".repeat(11))))
        assertTrue("more than" in refused(mapOf("a" to "x".repeat(8), "b" to "x".repeat(8))))
        assertTrue("too many" in refused(mapOf("a" to "", "b" to "", "c" to "")))
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun filesThatAreNotPacksAreRefusedWithAReason() {
        val text = work.resolve("text.zip").also { it.writeText("not a zip") }
        assertTrue("not a zip" in refusal { importZip(text) })
        assertTrue("no manifest.json" in refusal { importZip(zip(mapOf("a" to "b"))) })
        assertTrue("could not be read" in refusal { importZip(zip(mapOf("manifest.json" to "{"))) })
        assertTrue("not a CurseForge" in refusal { importZip(zip(mapOf("manifest.json" to """{"minecraft":{"version":"1.21.1"}}"""))) })
        assertTrue("Forge" in refusal { importZip(packZip(emptyList(), loader = "forge-52.0.1")) })
    }

    @Test
    fun aFileThatCurseForgeNoLongerHasStopsTheImport() {
        curseForge.add(1, "a.jar", "a")
        assertTrue("no longer has 1" in refusal { importZip(packZip(listOf(1, 99))) })
        curseForge.files[1] = curseForge.files.getValue(1).copy(hashes = emptyList())
        assertTrue("no SHA-1" in refusal { importZip(packZip(listOf(1))) })
    }

    @Test
    fun aPackThatIsInUseIsNotChanged() {
        val pack = importZip(packZip(emptyList(), mapOf("config/a" to "1")))
        val claim = assertNotNull(LaunchClaim.tryAcquire(store.gameDir(pack.id)))
        claim.use { assertTrue("busy" in refusal { importZip(packZip(emptyList(), mapOf("config/a" to "2"))) }) }
        assertEquals("1", pack.file("config/a").readText())
    }

    @Test
    fun anImportThatStoppedPartwayIsMarkedAndTheNextOneCleansUp() {
        curseForge.add(1, "a.jar", "a")
        val pack = importZip(packZip(listOf(1)))
        // A folder in the way of a file makes the import fail after it began to change the pack.
        Files.createDirectories(pack.file("mods/b.jar/in the way"))
        curseForge.add(2, "b.jar", "b")
        assertFailsWith<IOException> { importer.importZip(packZip(listOf(2)), curseForge, emptyList()) }
        val broken = assertNotNull(store.find(pack.id))
        assertFalse(broken.complete)

        deleteRecursively(pack.file("mods/b.jar"))
        curseForge.add(3, "c.jar", "c")
        assertTrue(importZip(packZip(listOf(3))).complete)
        assertEquals(listOf("c.jar"), Files.list(pack.file("mods")).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun packsWithDifferentNamesNeverShareAFolder() {
        val first = importZip(packZip(emptyList(), mapOf("a" to "1"), name = "My Pack"))
        val second = importZip(packZip(emptyList(), mapOf("a" to "2"), name = "My-Pack!"))
        assertEquals(listOf("my-pack", "my-pack-2"), listOf(first.id, second.id))
        assertEquals("modpack-con", importZip(packZip(emptyList(), mapOf("a" to "3"), name = "CON")).id)
        assertEquals("modpack", importZip(packZip(emptyList(), mapOf("a" to "4"), name = "包")).id)
    }

    @Test
    fun removingAPackDeletesItsFolderOnly() {
        val pack = importZip(packZip(emptyList(), mapOf("config/a" to "1"), name = "One"))
        val other = importZip(packZip(emptyList(), mapOf("config/a" to "1"), name = "Two"))
        assertNotNull(LaunchClaim.tryAcquire(store.gameDir(pack.id))).use { store.deleteContents(pack.id) }
        store.deleteEmpty(pack.id)
        assertFalse(store.gameDir(pack.id).exists())
        assertEquals(listOf(other), store.list())
        assertNull(store.find("../two"))
    }

    // ---- The CurseForge app's folder ----

    /** The fields and their names are those of a real minecraftinstance.json for a NeoForge 1.21.1 pack. */
    private fun appFolder(
        mods: Map<String, String>,
        recorded: Map<String, String> = mods,
        extra: Map<String, String> = emptyMap(),
        projects: Map<String, Long> = emptyMap(),
        packProjects: List<Long> = emptyList(),
    ): Path {
        val root = Files.createDirectories(work.resolve("Instances/ATM10"))
        for ((path, text) in mods.mapKeys { "mods/${it.key}" } + extra) {
            Files.createDirectories(root.resolve(path).parent)
            root.resolve(path).writeText(text)
        }
        val addons = recorded.entries.joinToString { (name, text) ->
            """{"addonID":${projects[name] ?: 1000},"fileNameOnDisk":"$name","isModified":false,"isEnabled":true,"installedFile":{"id":5,"fileName":"$name",
                "fileNameOnDisk":"$name","hashes":[{"type":1,"value":"${sha1(text)}"},{"type":2,"value":"0"}]}}"""
        }
        val file = root.resolve(ModpackImporter.INSTANCE_FILE)
        file.writeText(
            """{"baseModLoader":{"forgeVersion":"21.1.268","name":"neoforge-21.1.268","type":6},"manifest":
                {"name":"All the Mods 10 - ATM10","version":"8.8","files":[${packProjects.joinToString { """{"projectID":$it,"fileID":1,"required":true}""" }}]},"name":"ATM10 (1)","gameVersion":"1.21.1",
                "installedModpack":null,"allocatedMemory":8032,"installedAddons":[$addons]}""",
        )
        return file
    }

    @Test
    fun aFolderFromTheAppIsCopiedWithoutWorldsOrLogs() {
        val file = appFolder(
            mods = mapOf("Super Factory Manager (SFM)-4.34.0.jar" to "sfm", "off.jar.disabled" to "off"),
            recorded = mapOf("Super Factory Manager (SFM)-4.34.0.jar" to "sfm", "off.jar" to "off"),
            extra = mapOf(
                "config/x/y.toml" to "y", "kubejs/a.js" to "k", "saves/W/level.dat" to "w", "logs/latest.log" to "l", "options.txt" to "o",
                "config/logs/keep.txt" to "keep",
            ),
        )
        val pack = assertIs<ImportResult.Installed>(importer.importAppFolder(file)).pack
        assertEquals("All the Mods 10 - ATM10 8.8", pack.label)
        assertEquals("sfm", pack.file("mods/Super Factory Manager (SFM)-4.34.0.jar").readText())
        assertTrue(pack.file("mods/off.jar.disabled").exists())
        assertEquals("y", pack.file("config/x/y.toml").readText())
        assertEquals("keep", pack.file("config/logs/keep.txt").readText())
        assertEquals("o", pack.file("options.txt").readText())
        assertFalse(pack.file("saves").exists() || pack.file("logs").exists() || pack.file(ModpackImporter.INSTANCE_FILE).exists())
        assertEquals("w", file.resolveSibling("saves/W/level.dat").readText(), "the app's folder is not changed")
        assertEquals(setOf("Super Factory Manager (SFM)-4.34.0.jar", "off.jar"), pack.managedNames())
        assertTrue(store.missingMods(pack).isEmpty())
    }

    @Test
    fun aZipUpdatesAPackThatCameFromTheApp() {
        val pack = assertIs<ImportResult.Installed>(importer.importAppFolder(appFolder(mapOf("a.jar" to "a")))).pack
        curseForge.add(1, "a.jar", "a")
        curseForge.add(2, "b.jar", "b")
        val updated = importZip(packZip(listOf(1, 2), name = "All the Mods 10 - ATM10", version = "8.9"))
        assertEquals(pack.id, updated.id)
        assertEquals(listOf("b.jar"), curseForge.downloaded.toList())
    }

    @Test
    fun importingAFolderAgainKeepsWhatThePlayerDidInLickity() {
        val extra = mapOf(
            "journeymap/waypoints.json" to "app", "config/edited.toml" to "1", "config/both.toml" to "1", "config/plain.toml" to "1",
            "kubejs/gone.js" to "g",
        )
        val pack = assertIs<ImportResult.Installed>(importer.importAppFolder(appFolder(mapOf("a.jar" to "a"), extra = extra))).pack
        pack.file("journeymap/waypoints.json").writeText("lickity")
        pack.file("config/edited.toml").writeText("player")
        pack.file("config/both.toml").writeText("player")

        val file = appFolder(
            mapOf("a.jar" to "a"),
            extra = mapOf("journeymap/waypoints.json" to "app2", "config/both.toml" to "2", "config/plain.toml" to "2"),
        )
        Files.delete(file.resolveSibling("kubejs/gone.js"))
        val result = assertIs<ImportResult.Installed>(importer.importAppFolder(file))
        assertEquals("lickity", pack.file("journeymap/waypoints.json").readText())
        assertEquals("player", pack.file("config/edited.toml").readText(), "the pack did not change this file")
        assertEquals("2", pack.file("config/both.toml").readText())
        assertEquals("player", pack.file(".lickity-replaced/config/both.toml").readText())
        assertEquals("2", pack.file("config/plain.toml").readText())
        assertFalse(pack.file(".lickity-replaced/config/plain.toml").exists())
        assertFalse(pack.file("kubejs/gone.js").exists())
        assertTrue(result.notes.any { "both.toml" in it })
    }

    @Test
    fun aZipUpdateKeepsThePlayersOwnFilesFromTheApp() {
        val names = mapOf("pack-1.jar" to "p1", "mine.jar" to "m", "extra-1.jar" to "e1")
        val file = appFolder(
            mods = names + ("dropped in.jar" to "d"),
            recorded = names,
            extra = mapOf("schematics/house.nbt" to "h", "resourcepacks/mine.zip" to "r", "config/jei/world/x.ini" to "b", "kubejs/old.js" to "o"),
            projects = mapOf("pack-1.jar" to 1, "mine.jar" to 2, "extra-1.jar" to 3),
            packProjects = listOf(1, 3),
        )
        val pack = assertIs<ImportResult.Installed>(importer.importAppFolder(file)).pack
        assertEquals(setOf("pack-1.jar", "extra-1.jar"), pack.managedNames())

        curseForge.add(1, "pack-2.jar", "p2")
        curseForge.add(3, "extra-2.jar", "e2")
        val zip = packZip(listOf(1, 3), optional = setOf(3), name = "All the Mods 10 - ATM10", version = "8.9")
        val result = assertIs<ImportResult.Installed>(importer.importZip(zip, curseForge, emptyList()))
        val mods = Files.list(pack.file("mods")).use { s -> s.map { it.fileName.toString() }.toList() }.toSet()
        assertEquals(setOf("pack-2.jar", "extra-2.jar", "mine.jar", "dropped in.jar"), mods, "the optional mod was on, so it stays on")
        for (kept in listOf("schematics/house.nbt", "resourcepacks/mine.zip", "config/jei/world/x.ini")) assertTrue(pack.file(kept).exists(), kept)
        assertFalse(pack.file("kubejs/old.js").exists())
        assertTrue(result.notes.any { "mine.jar" in it && "dropped in.jar" in it })
    }

    @Test
    fun anOptionalModStaysOnWhenItsFileNameChanges() {
        curseForge.add(1, "extra-1.jar", "1")
        val pack = importZip(packZip(listOf(1), optional = setOf(1)))
        Files.move(pack.file("mods/extra-1.jar.disabled"), pack.file("mods/extra-1.jar"))
        curseForge.add(1, "extra-2.jar", "2")
        importZip(packZip(listOf(1), optional = setOf(1), version = "2"))
        assertEquals(listOf("extra-2.jar"), Files.list(pack.file("mods")).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun aDamagedModIsRepairedAndAnEditedFileKeptWhenTheSameZipIsImportedAgain() {
        curseForge.add(1, "a.jar", "a")
        val zip = packZip(listOf(1), mapOf("config/a.toml" to "1"))
        val pack = importZip(zip)
        pack.file("mods/a.jar").writeText("damaged")
        pack.file("config/a.toml").writeText("player")
        importZip(zip)
        assertEquals("a", pack.file("mods/a.jar").readText())
        assertEquals("player", pack.file("config/a.toml").readText())
        assertFalse(pack.file(".lickity-replaced").exists())
    }

    @Test
    fun anUpdateThatStoppedStillReplacesAnEditedFileOnTheNextTry() {
        val pack = importZip(packZip(emptyList(), mapOf("config/a.toml" to "1")))
        pack.file("config/a.toml").writeText("player")
        Files.createDirectories(pack.file("a-first/in the way"))
        val update = packZip(emptyList(), linkedMapOf("a-first" to "x", "config/a.toml" to "2"), version = "2")
        assertFailsWith<IOException> { importer.importZip(update, null, emptyList()) }
        deleteRecursively(pack.file("a-first"))
        importZip(update)
        assertEquals("2", pack.file("config/a.toml").readText())
        assertEquals("player", pack.file(".lickity-replaced/config/a.toml").readText())
        assertTrue(assertNotNull(store.find(pack.id)).previous.isEmpty())
    }

    private fun mods(pack: InstalledPack): Set<String> =
        Files.list(pack.file("mods")).use { s -> s.map { it.fileName.toString() }.toList() }.toSet()

    /** Starts [zip] and lets it fail after the old files are removed and before the new ones are placed. */
    private fun importAndStop(pack: InstalledPack, zip: Path) {
        val blocker = pack.file("config/blocker")
        Files.createDirectories(blocker.resolve("in the way"))
        assertFailsWith<IOException> { importer.importZip(zip, curseForge, emptyList()) }
        deleteRecursively(blocker)
        assertFalse(assertNotNull(store.find(pack.id)).complete)
    }

    @Test
    fun aFileChangedInTheAppIsKeptAsideWhenAZipReplacesIt() {
        val pack = assertIs<ImportResult.Installed>(importer.importAppFolder(appFolder(mapOf("a.jar" to "a"), extra = mapOf("config/a.toml" to "mine")))).pack
        val zip = packZip(emptyList(), mapOf("config/a.toml" to "pack"), name = "All the Mods 10 - ATM10")
        val result = assertIs<ImportResult.Installed>(importer.importZip(zip, null, emptyList()))
        assertEquals("pack", pack.file("config/a.toml").readText())
        assertEquals("mine", pack.file(".lickity-replaced/config/a.toml").readText())
        assertTrue(result.notes.any { "a.toml" in it })
    }

    @Test
    fun aModOfThePlayerSurvivesAnImportThatStopped() {
        val pack = importZip(packZip(emptyList(), mapOf("config/x" to "1")))
        Files.createDirectories(pack.file("mods"))
        pack.file("mods/y.jar").writeText("mine")
        val update = packZip(emptyList(), linkedMapOf("config/blocker" to "b", "mods/y.jar" to "pack"), version = "2")
        importAndStop(pack, update)

        val back = assertIs<ImportResult.Installed>(importer.importZip(packZip(emptyList(), mapOf("config/x" to "1")), null, emptyList()))
        assertEquals("mine", pack.file("mods/y.jar").readText())
        assertTrue(back.notes.any { "y.jar" in it })
        importAndStop(pack, update)
        importZip(update)
        assertEquals("pack", pack.file("mods/y.jar").readText())
        assertEquals("mine", pack.file(".lickity-replaced/mods/y.jar").readText())
    }

    @Test
    fun aModThatStayedIsReplacedOnceThePackHasItItself() {
        val file = appFolder(mapOf("p.jar" to "p", "mine-1.jar" to "1"), projects = mapOf("p.jar" to 1, "mine-1.jar" to 2), packProjects = listOf(1))
        val pack = assertIs<ImportResult.Installed>(importer.importAppFolder(file)).pack
        val name = "All the Mods 10 - ATM10"
        curseForge.add(1, "p.jar", "p")
        importZip(packZip(listOf(1), name = name, version = "8.9"))
        assertEquals(setOf("p.jar", "mine-1.jar"), mods(pack))
        curseForge.add(2, "mine-2.jar", "2")
        importZip(packZip(listOf(1, 2), name = name, version = "8.10"))
        assertEquals(setOf("p.jar", "mine-2.jar"), mods(pack))
    }

    @Test
    fun anOptionalModStaysOnAcrossAStoppedImportAndAnotherRename() {
        curseForge.add(1, "x-1.jar", "1")
        val pack = importZip(packZip(listOf(1), optional = setOf(1)))
        Files.move(pack.file("mods/x-1.jar.disabled"), pack.file("mods/x-1.jar"))
        curseForge.add(1, "x-2.jar", "2")
        curseForge.add(9, "first.jar", "f")
        // The listed files come first, so a folder in the way of the first one stops the import before x-2.jar is placed.
        Files.createDirectories(pack.file("mods/first.jar/in the way"))
        assertFailsWith<IOException> { importer.importZip(packZip(listOf(9, 1), optional = setOf(1), version = "2"), curseForge, emptyList()) }
        deleteRecursively(pack.file("mods/first.jar"))
        assertEquals(emptySet(), mods(pack))
        curseForge.add(1, "x-3.jar", "3")
        importZip(packZip(listOf(1), optional = setOf(1), version = "3"))
        assertEquals(setOf("x-3.jar"), mods(pack))
    }

    @Test
    fun twoOptionalFilesOfOneProjectAreTurnedOnSeparately() {
        curseForge.add(1, "a.jar", "a")
        curseForge.add(2, "b.jar", "b")
        val manifest = """{"minecraft":{"version":"1.21.1","modLoaders":[{"id":"neoforge-21.1.268","primary":true}]},
            "manifestType":"minecraftModpack","name":"Two","version":"1","files":[{"projectID":1,"fileID":1,"required":false},
            {"projectID":1,"fileID":2,"required":false}],"overrides":"overrides"}"""
        val zip = zip(mapOf("manifest.json" to manifest))
        val pack = importZip(zip)
        Files.move(pack.file("mods/a.jar.disabled"), pack.file("mods/a.jar"))
        importZip(zip)
        assertEquals(setOf("a.jar", "b.jar.disabled"), mods(pack))
    }

    @Test
    fun aModThatIsThereOnAndOffKeepsBothCopies() {
        val file = appFolder(mapOf("x.jar" to "new", "x.jar.disabled" to "old"), recorded = emptyMap())
        val pack = assertIs<ImportResult.Installed>(importer.importAppFolder(file)).pack
        importer.importAppFolder(file)
        assertEquals("new", pack.file("mods/x.jar").readText())
        assertEquals("old", pack.file("mods/x.jar.disabled").readText())
    }

    @Test
    fun anInstalledFileIsNotAskedForAgainAfterItWasTurnedOn() {
        curseForge.add(1, "x.jar", "x", blocked = true)
        val downloads = Files.createDirectories(work.resolve("Downloads"))
        downloads.resolve("x.jar").writeText("x")
        val zip = packZip(listOf(1), optional = setOf(1))
        val pack = importZip(zip, folders = listOf(downloads))
        Files.move(pack.file("mods/x.jar.disabled"), pack.file("mods/x.jar"))
        Files.delete(downloads.resolve("x.jar"))
        importZip(zip, folders = listOf(downloads))
        assertEquals(setOf("x.jar"), mods(pack))
    }

    @Test
    fun aFileCanTakeTheNameOfAnOldFolder() {
        val pack = importZip(packZip(emptyList(), mapOf("config/foo/a.toml" to "1")))
        importZip(packZip(emptyList(), mapOf("config/foo" to "2"), version = "2"))
        assertEquals("2", pack.file("config/foo").readText())
    }

    @Test
    fun anImportKeepsTheDownloadsOfAnotherThatWaits() {
        curseForge.add(1, "a.jar", "a")
        curseForge.add(2, "b.jar", "b", blocked = true)
        assertIs<ImportResult.NeedsFiles>(importer.importZip(packZip(listOf(1, 2), name = "Waiting"), curseForge, emptyList()))
        curseForge.add(3, "c.jar", "c")
        importZip(packZip(listOf(3), name = "Other"))
        assertEquals(listOf(sha1("a")), Files.list(store.root.resolve(".downloads")).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun aPackIsFoundByNameAlsoWhenALowerFolderIsFree() {
        val first = importZip(packZip(emptyList(), mapOf("a" to "1"), name = "包"))
        val second = importZip(packZip(emptyList(), mapOf("a" to "1"), name = "模组"))
        assertNotNull(LaunchClaim.tryAcquire(store.gameDir(first.id))).use { store.deleteContents(first.id) }
        store.deleteEmpty(first.id)
        assertEquals(second.id, importZip(packZip(emptyList(), mapOf("a" to "2"), name = "模组")).id)
    }

    @Test
    fun aRemovalThatStopsCanBeTriedAgain() {
        val pack = importZip(packZip(emptyList(), mapOf("config/a" to "1")))
        if (!System.getProperty("os.name").startsWith("Windows")) return
        // Windows does not delete a file that a program holds open like this.
        java.io.RandomAccessFile(pack.file("config/a").toFile(), "r").use { open ->
            open.channel.lock(0, 1, true).use {
                assertFailsWith<IOException> { store.deleteContents(pack.id) }
            }
        }
        assertFalse(assertNotNull(store.list().singleOrNull()).complete)
        store.deleteContents(pack.id)
        store.deleteEmpty(pack.id)
        assertFalse(store.gameDir(pack.id).exists())
    }

    @Test
    fun aDamagedRecordIsExplainedAndNotOverwritten() {
        val pack = importZip(packZip(emptyList(), mapOf("config/a" to "1")))
        pack.file(".lickity-pack.json").writeText("{")
        assertTrue("damaged" in refusal { importZip(packZip(emptyList(), mapOf("config/a" to "2"))) })
        assertEquals("1", pack.file("config/a").readText())
    }

    @Test
    fun logsInAZipAreLeftOut() {
        val pack = importZip(packZip(emptyList(), mapOf("hs_err_pid1.log" to "x", "latest.log" to "x", "config/keep.log" to "k")))
        assertFalse(pack.file("hs_err_pid1.log").exists() || pack.file("latest.log").exists())
        assertTrue(pack.file("config/keep.log").exists())
    }

    @Test
    fun linksInTheAppsFolderAreNotFollowed() {
        val outside = Files.createDirectories(work.resolve("outside"))
        outside.resolve("secret.txt").writeText("s")
        val file = appFolder(mapOf("a.jar" to "a"))
        val link = file.resolveSibling("shared")
        if (System.getProperty("os.name").startsWith("Windows")) {
            assertEquals(0, ProcessBuilder("cmd", "/c", "mklink", "/J", "$link", "$outside").redirectErrorStream(true).start().waitFor())
        } else {
            Files.createSymbolicLink(link, outside)
        }
        val result = assertIs<ImportResult.Installed>(importer.importAppFolder(file))
        assertFalse(result.pack.file("shared").exists())
        assertTrue(result.notes.any { "shared" in it })
        assertTrue(outside.resolve("secret.txt").exists())
    }

    @Test
    fun aFolderTheAppHasNotFinishedOrThatWasDamagedIsRefused() {
        val unfinished = refusal { importer.importAppFolder(appFolder(mapOf("a.jar" to "a"), recorded = mapOf("a.jar" to "a", "b.jar" to "b"))) }
        assertTrue("1 mods" in unfinished && "b.jar" in unfinished, unfinished)
        val damaged = refusal { importer.importAppFolder(appFolder(mapOf("a.jar" to "a"), recorded = mapOf("a.jar" to "other"))) }
        assertTrue("checksum" in damaged && "a.jar" in damaged, damaged)
        assertTrue(leftovers().isEmpty())
        assertTrue(ModpackImporter.INSTANCE_FILE in refusal { importer.importAppFolder(work.resolve("other.json")) })
    }

    @Test
    fun onlyPagesOnCurseForgesSiteAreOpened() {
        assertTrue(ModpackImporter.isCurseForgePage("https://www.curseforge.com/minecraft/mc-mods/a/files/1"))
        for (url in listOf("http://www.curseforge.com/a", "https://curseforge.com.example.com/a", "file:///c:/x", "https://a@www.curseforge.com/")) {
            assertFalse(ModpackImporter.isCurseForgePage(url), url)
        }
    }
}
