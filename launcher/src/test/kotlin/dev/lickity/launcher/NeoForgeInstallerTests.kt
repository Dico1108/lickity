package dev.lickity.launcher

import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.install.NeoForgeInstaller
import dev.lickity.launcher.mojang.NeoForgeInstallProfile
import dev.lickity.launcher.pack.ModLoader
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class NeoForgeInstallerTests {
    private fun jar(dir: Path, name: String, level: Int, vararg entries: Pair<String, String>): Path {
        val file = dir.resolve(name)
        ZipOutputStream(Files.newOutputStream(file)).use { zip ->
            zip.setLevel(level)
            for ((entry, text) in entries) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun theDigestIgnoresCompressionAndOrderButNotNamesOrContents() {
        val dir = createTempDirectory("digest")
        val text = "a".repeat(5000)
        val base = jar(dir, "1.jar", Deflater.BEST_COMPRESSION, "a.txt" to text, "b.txt" to "two")
        val repacked = jar(dir, "2.jar", Deflater.NO_COMPRESSION, "b.txt" to "two", "a.txt" to text)
        assertNotEquals(Files.size(base), Files.size(repacked))
        val digest = NeoForgeInstaller.contentDigest(base)
        assertEquals(digest, NeoForgeInstaller.contentDigest(repacked))

        val changed = jar(dir, "3.jar", Deflater.BEST_COMPRESSION, "a.txt" to text, "b.txt" to "TWO")
        val renamed = jar(dir, "4.jar", Deflater.BEST_COMPRESSION, "a.txt" to text, "c.txt" to "two")
        val extra = jar(dir, "5.jar", Deflater.BEST_COMPRESSION, "a.txt" to text, "b.txt" to "two", "c.txt" to "")
        for (other in listOf(changed, renamed, extra)) assertNotEquals(digest, NeoForgeInstaller.contentDigest(other))
    }

    @Test
    fun knownValuesAreFilledInAndAnUnknownOneStopsTheInstall() {
        val variables = mapOf("SIDE" to "client", "OUT" to "C:\\a\\\$1")
        assertEquals("client", NeoForgeInstaller.substitute("{SIDE}", variables))
        assertEquals("--out=C:\\a\\\$1", NeoForgeInstaller.substitute("--out={OUT}", variables))
        assertEquals("--task", NeoForgeInstaller.substitute("--task", variables))
        assertFailsWith<IOException> { NeoForgeInstaller.substitute("{MISSING}", variables) }
    }

    @Test
    fun theInstallProfileIsRead() {
        val profile = Json { ignoreUnknownKeys = true }.decodeFromString(
            NeoForgeInstallProfile.serializer(),
            """
            {"spec":1,"version":"neoforge-1","minecraft":"1.21.1",
             "data":{"PATCHED":{"client":"[a:b:1:client]","server":"[a:b:1:server]"}},
             "processors":[{"sides":["server"],"jar":"t:x:1","classpath":[],"args":["--a"]},{"jar":"t:y:1","args":["{PATCHED}"]}],
             "libraries":[{"name":"t:y:1","downloads":{"artifact":{"path":"t/y/1/y-1.jar","url":"https://example.invalid/y.jar","sha1":"00","size":1}}}]}
            """.trimIndent(),
        )
        assertEquals("[a:b:1:client]", profile.data.getValue("PATCHED").client)
        assertEquals(listOf(listOf("server"), null), profile.processors.map { it.sides })
        assertEquals("t/y/1/y-1.jar", profile.libraries.single().downloads?.artifact?.path)
    }

    @Test
    fun eachLoaderHasItsOwnGameFolderAndFabricKeepsItsOldOne() {
        assertEquals("1.21.1", AppPaths.gameDir(ModLoader.FABRIC).fileName.toString())
        assertEquals("1.21.1-neoforge", AppPaths.gameDir(ModLoader.NEOFORGE).fileName.toString())
    }

    @Test
    fun settingsSavedBeforeNeoForgeWasAddedKeepFabric() {
        val old = Json.decodeFromString(LauncherSettings.serializer(), """{"maxMemoryMb":4096}""")
        assertEquals(ModLoader.FABRIC, old.loader)
        val chosen = Json.decodeFromString(LauncherSettings.serializer(), """{"loader":"neoforge"}""")
        assertEquals(ModLoader.NEOFORGE, chosen.loader)
    }

    @Test
    fun optionsThatWouldLoadOtherCodeIntoNeoForgeAreRemoved() {
        val typed = "-Dfml.modFolders=x -DlegacyClassPath.file=y -DignoreList=z -DmergeModules=a -DlibraryDirectory=b -Dbsl.debug=true"
        val settings = LauncherSettings(jvmArgs = "$typed -XX:+UseZGC")
        assertEquals(typed.split(" "), settings.removedJvmOptions())
        assertTrue("-XX:+UseZGC" in settings.jvmOptionTokens())
    }
}
