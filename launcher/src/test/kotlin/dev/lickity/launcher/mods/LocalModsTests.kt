package dev.lickity.launcher.mods

import dev.lickity.launcher.pack.ModLoader
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LocalModsTests {
    private fun fabricJar(dir: Path, name: String): Path {
        val jar = dir.resolve(name)
        ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            zip.putNextEntry(ZipEntry("fabric.mod.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
        return jar
    }

    private fun plainJar(dir: Path, name: String): Path {
        val jar = dir.resolve(name)
        ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
            zip.write("Manifest-Version: 1.0\n".toByteArray())
            zip.closeEntry()
        }
        return jar
    }

    private fun refusedReason(result: LocalMods.Result): String {
        assertIs<LocalMods.Result.Refused>(result)
        return result.reason
    }

    @Test
    fun aFabricJarIsAddedAsAnEnabledLocalMod() {
        val work = createTempDirectory("local-mods")
        val modsDir = work.resolve("mods")
        val result = LocalMods.add(fabricJar(work, "my-mod.jar"), modsDir, emptySet(), ModLoader.FABRIC)
        assertIs<LocalMods.Result.Done>(result)
        assertEquals(listOf(LocalMods.Entry("my-mod.jar", enabled = true, managed = false)), LocalMods.list(modsDir, emptySet()))
    }

    @Test
    fun namesWithSpacesAndBracketsAreAccepted() {
        val work = createTempDirectory("local-mods")
        val name = "[1.21.1] Someone's Mod (x)+1.jar"
        assertIs<LocalMods.Result.Done>(LocalMods.add(fabricJar(work, name), work.resolve("mods"), emptySet(), ModLoader.FABRIC))
        assertTrue(Files.exists(work.resolve("mods").resolve(name)))
    }

    @Test
    fun anArchiveEntryWithAPathInItsNameIsRefused() {
        val work = createTempDirectory("local-mods")
        val outside = work.resolve("outside.jar").also { it.writeText("keep") }
        val archive = zipOf(work, "mods.zip", mapOf("..\\outside.jar" to ByteArray(3), "$outside" to ByteArray(3)))
        assertIs<LocalMods.Result.Refused>(LocalMods.addFile(archive, work.resolve("mods"), emptySet(), ModLoader.FABRIC))
        assertEquals("keep", Files.readString(outside))
        assertTrue(LocalMods.list(work.resolve("mods"), emptySet()).isEmpty())
    }

    @Test
    fun aJarWithoutFabricModJsonIsRefused() {
        val work = createTempDirectory("local-mods")
        val reason = refusedReason(LocalMods.add(plainJar(work, "plain.jar"), work.resolve("mods"), emptySet(), ModLoader.FABRIC))
        assertTrue(reason.contains("fabric.mod.json"))
    }

    @Test
    fun aModForTheOtherLoaderIsRefusedAndTheMessageNamesBoth() {
        val work = createTempDirectory("local-mods")
        val neoForge = zipOf(work, "neo.jar", mapOf("META-INF/neoforge.mods.toml" to ByteArray(0)))
        val onFabric = refusedReason(LocalMods.add(neoForge, work.resolve("mods"), emptySet(), ModLoader.FABRIC))
        assertTrue(onFabric.contains("That is a NeoForge mod") && onFabric.contains("Fabric is selected"), onFabric)

        val onNeoForge = refusedReason(LocalMods.add(fabricJar(work, "fab.jar"), work.resolve("mods"), emptySet(), ModLoader.NEOFORGE))
        assertTrue(onNeoForge.contains("That is a Fabric mod") && onNeoForge.contains("NeoForge is selected"), onNeoForge)
        assertTrue(LocalMods.list(work.resolve("mods"), emptySet()).isEmpty())
    }

    @Test
    fun neoForgeAcceptsItsModsLibrariesAndJarsMadeForBothLoaders() {
        val work = createTempDirectory("local-mods")
        val library = "Manifest-Version: 1.0\r\nFMLModType: LIBRARY\r\n\r\n".toByteArray()
        val jars = listOf(
            zipOf(work, "mod.jar", mapOf("META-INF/neoforge.mods.toml" to ByteArray(0))),
            zipOf(work, "library.jar", mapOf("META-INF/MANIFEST.MF" to library)),
            zipOf(work, "both.jar", mapOf("fabric.mod.json" to ByteArray(0), "META-INF/neoforge.mods.toml" to ByteArray(0))),
        )
        for (jar in jars) assertIs<LocalMods.Result.Done>(LocalMods.add(jar, work.resolve("mods"), emptySet(), ModLoader.NEOFORGE))
        assertIs<LocalMods.Result.Done>(LocalMods.add(jars[2], work.resolve("fabric"), emptySet(), ModLoader.FABRIC))
    }

    @Test
    fun aFabricModWithAManifestJavaCannotParseIsStillAccepted() {
        val work = createTempDirectory("local-mods")
        val manifest = "Manifest-Version: 1.0\nBuilt By: me\n".toByteArray()
        val jar = zipOf(work, "odd.jar", mapOf("fabric.mod.json" to ByteArray(0), "META-INF/MANIFEST.MF" to manifest))
        assertIs<LocalMods.Result.Done>(LocalMods.add(jar, work.resolve("mods"), emptySet(), ModLoader.FABRIC))
    }

    @Test
    fun aModForOldForgeIsRefusedOnNeoForge() {
        val work = createTempDirectory("local-mods")
        val old = zipOf(work, "old.jar", mapOf("META-INF/mods.toml" to ByteArray(0)))
        val reason = refusedReason(LocalMods.add(old, work.resolve("mods"), emptySet(), ModLoader.NEOFORGE))
        assertTrue(reason.contains("not a NeoForge mod"), reason)
    }

    private fun zipOf(dir: Path, name: String, entries: Map<String, ByteArray>): Path {
        val zipPath = dir.resolve(name)
        ZipOutputStream(Files.newOutputStream(zipPath)).use { zip ->
            for ((entryName, bytes) in entries) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return zipPath
    }

    @Test
    fun aZipWithFabricJarsAddsThemAndSkipsOthers() {
        val work = createTempDirectory("local-mods")
        val modsDir = work.resolve("mods")
        val fabric = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("fabric.mod.json"))
                zip.write("{}".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        val plain = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
                zip.write("Manifest-Version: 1.0\n".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        val zip = zipOf(
            work,
            "bundle.zip",
            mapOf("good.jar" to fabric, "mods/also-good.jar" to fabric, "plain.jar" to plain, "deep/nested.jar" to fabric),
        )
        val result = LocalMods.addFile(zip, modsDir, emptySet(), ModLoader.FABRIC)
        assertIs<LocalMods.Result.Done>(result)
        assertTrue(result.message.contains("good.jar"))
        assertTrue(result.message.contains("also-good.jar"))
        assertTrue(result.message.contains("plain.jar"))
        assertEquals(
            listOf("also-good.jar", "good.jar"),
            LocalMods.list(modsDir, emptySet()).map { it.fileName },
        )
    }

    @Test
    fun aZipWithNoModJarsIsRefusedWithAModpackExplanation() {
        val work = createTempDirectory("local-mods")
        val zip = zipOf(work, "pack.zip", mapOf("manifest.json" to "{}".toByteArray(), "overrides/config.txt" to "x".toByteArray()))
        val reason = refusedReason(LocalMods.addFile(zip, work.resolve("mods"), emptySet(), ModLoader.FABRIC))
        assertTrue(reason.contains("modpack", ignoreCase = true))
    }

    @Test
    fun aZipCannotOverwriteAPackModOrAnExistingLocalMod() {
        val work = createTempDirectory("local-mods")
        val modsDir = work.resolve("mods")
        Files.createDirectories(modsDir)
        val existing = modsDir.resolve("taken.jar").also { it.writeText("original") }
        val fabric = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("fabric.mod.json"))
                zip.write("{}".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        val zip = zipOf(work, "bundle.zip", mapOf("taken.jar" to fabric))
        val result = refusedReason(LocalMods.addFile(zip, modsDir, emptySet(), ModLoader.FABRIC))
        assertTrue(result.contains("already"))
        assertEquals("original", Files.readString(existing))
    }

    @Test
    fun aNonJarFileIsRefused() {
        val work = createTempDirectory("local-mods")
        val text = work.resolve("notes.txt").also { it.writeText("hi") }
        refusedReason(LocalMods.add(text, work.resolve("mods"), emptySet(), ModLoader.FABRIC))
    }

    @Test
    fun aNameUsedByAPackModIsRefused() {
        val work = createTempDirectory("local-mods")
        val reason = refusedReason(
            LocalMods.add(fabricJar(work, "sodium.jar"), work.resolve("mods"), setOf("sodium.jar"), ModLoader.FABRIC),
        )
        assertTrue(reason.contains("pack mod"))
    }

    @Test
    fun anExistingNameIsNotOverwritten() {
        val work = createTempDirectory("local-mods")
        val modsDir = work.resolve("mods")
        LocalMods.add(fabricJar(work, "dup.jar"), modsDir, emptySet(), ModLoader.FABRIC)
        refusedReason(LocalMods.add(fabricJar(work, "dup.jar"), modsDir, emptySet(), ModLoader.FABRIC))
    }

    @Test
    fun aDisabledLocalModKeepsItsJarUnderADisabledName() {
        val work = createTempDirectory("local-mods")
        val modsDir = work.resolve("mods")
        LocalMods.add(fabricJar(work, "toggle.jar"), modsDir, emptySet(), ModLoader.FABRIC)

        assertIs<LocalMods.Result.Done>(LocalMods.setEnabled(modsDir, "toggle.jar", enabled = false, managedNames = emptySet()))
        assertTrue(Files.exists(modsDir.resolve("toggle.jar.disabled")))
        assertEquals(
            listOf(LocalMods.Entry("toggle.jar.disabled", enabled = false, managed = false)),
            LocalMods.list(modsDir, emptySet()),
        )

        assertIs<LocalMods.Result.Done>(LocalMods.setEnabled(modsDir, "toggle.jar.disabled", enabled = true, managedNames = emptySet()))
        assertTrue(Files.exists(modsDir.resolve("toggle.jar")))
    }

    @Test
    fun aPackModCannotBeTurnedOffOrRemoved() {
        val work = createTempDirectory("local-mods")
        val modsDir = work.resolve("mods")
        Files.createDirectories(modsDir)
        Files.write(modsDir.resolve("lithium.jar"), ByteArray(1))
        val managed = setOf("lithium.jar")

        refusedReason(LocalMods.setEnabled(modsDir, "lithium.jar", enabled = false, managedNames = managed))
        refusedReason(LocalMods.remove(modsDir, "lithium.jar", managed))
        assertTrue(Files.exists(modsDir.resolve("lithium.jar")))
        assertEquals(
            listOf(LocalMods.Entry("lithium.jar", enabled = true, managed = true)),
            LocalMods.list(modsDir, managed),
        )
    }

    @Test
    fun aLocalModCanBeRemoved() {
        val work = createTempDirectory("local-mods")
        val modsDir = work.resolve("mods")
        LocalMods.add(fabricJar(work, "gone.jar"), modsDir, emptySet(), ModLoader.FABRIC)
        assertIs<LocalMods.Result.Done>(LocalMods.remove(modsDir, "gone.jar", emptySet()))
        assertFalse(Files.exists(modsDir.resolve("gone.jar")))
    }

    @Test
    fun aNameWithPathPartsIsNeverTouched() {
        val work = createTempDirectory("local-mods")
        val modsDir = work.resolve("mods")
        Files.createDirectories(modsDir)
        refusedReason(LocalMods.remove(modsDir, "../outside.jar", emptySet()))
    }
}
