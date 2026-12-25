package dev.lickity.launcher

import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.config.Look
import dev.lickity.launcher.config.SettingsStore
import dev.lickity.launcher.pack.ModLoader
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsStoreTests {
    private fun tempDir() = Files.createTempDirectory("lickity-settings-test")

    @Test
    fun savedSettingsLoadBackUnchanged() {
        val file = tempDir().resolve("nested").resolve("settings.json")
        val original = LauncherSettings(
            maxMemoryMb = 8192,
            jvmArgs = "-XX:+UseG1GC -XX:MaxGCPauseMillis=150",
            enableSodium = true,
            enableEntityCulling = true,
        )

        SettingsStore.save(original, file)

        assertTrue(Files.isRegularFile(file), "settings file was not written")
        assertEquals(original, SettingsStore.load(file))
    }

    @Test
    fun missingFileLoadsDefaults() {
        val file = tempDir().resolve("absent.json")
        assertEquals(LauncherSettings(), SettingsStore.load(file))
    }

    @Test
    fun corruptFileLoadsDefaults() {
        val file = tempDir().resolve("settings.json")
        Files.writeString(file, "{ not json")
        assertEquals(LauncherSettings(), SettingsStore.load(file))
    }

    @Test
    fun saveOverwritesPreviousValues() {
        val file = tempDir().resolve("settings.json")
        SettingsStore.save(LauncherSettings(maxMemoryMb = 4096), file)
        SettingsStore.save(LauncherSettings(maxMemoryMb = 10240), file)
        assertEquals(10240, SettingsStore.load(file).maxMemoryMb)
    }

    @Test
    fun savingTheLoaderKeepsEveryOtherSavedSetting() {
        val file = tempDir().resolve("settings.json")
        val original = LauncherSettings(maxMemoryMb = 12288, jvmArgs = "-XX:+UseZGC", enableSodium = true)
        SettingsStore.save(original, file)
        SettingsStore.saveLoader(ModLoader.NEOFORGE, file)
        assertEquals(original.copy(loader = ModLoader.NEOFORGE), SettingsStore.load(file))
    }

    @Test
    fun theChosenModpackIsSavedAndClearedWithTheLoader() {
        val file = tempDir().resolve("settings.json")
        SettingsStore.save(LauncherSettings(maxMemoryMb = 9000), file)
        SettingsStore.saveLoader(ModLoader.FABRIC, file, modpack = "atm10")
        assertEquals(LauncherSettings(maxMemoryMb = 9000, modpack = "atm10"), SettingsStore.load(file))
        SettingsStore.saveLoader(ModLoader.FABRIC, file)
        assertNull(SettingsStore.load(file).modpack)
    }

    @Test
    fun savingTheLookKeepsEveryOtherSavedSetting() {
        val file = tempDir().resolve("settings.json")
        val original = LauncherSettings(maxMemoryMb = 12288, loader = ModLoader.NEOFORGE, modpack = "atm10")
        SettingsStore.save(original, file)
        SettingsStore.saveLook(Look.SCENERY, darkMode = false, file)
        assertEquals(original.copy(look = Look.SCENERY, darkMode = false), SettingsStore.load(file))
    }

    @Test
    fun aFileFromBeforeThereWereLooksKeepsItsSettingsAndGetsTheSimpleLook() {
        val file = tempDir().resolve("settings.json")
        Files.writeString(file, """{"maxMemoryMb": 9216, "loader": "neoforge", "modpack": "atm10"}""")
        val loaded = SettingsStore.loadWithNotice(file)
        assertEquals(LauncherSettings(maxMemoryMb = 9216, loader = ModLoader.NEOFORGE, modpack = "atm10", look = Look.SIMPLE, darkMode = true), loaded.settings)
        assertNull(loaded.notice)
    }

    @Test
    fun savingTheLoaderNeverReplacesAFileThatCannotBeRead() {
        val file = tempDir().resolve("settings.json")
        // Not valid UTF-8, so reading it fails with an IOException on every system.
        val bytes = byteArrayOf(0x7B, 0xFF.toByte(), 0x7D)
        Files.write(file, bytes)
        assertFailsWith<IOException> { SettingsStore.saveLoader(ModLoader.NEOFORGE, file) }
        assertContentEquals(bytes, Files.readAllBytes(file))
    }

    @Test
    fun missingFileGivesNoNotice() {
        val file = tempDir().resolve("absent.json")
        assertNull(SettingsStore.loadWithNotice(file).notice)
    }

    @Test
    fun aSettingsFileThatCannotBeInspectedGivesDefaultsWithTheUnreadableNotice() {
        assumeTrue(isWindows, "the access rights are changed with icacls, so this test is skipped elsewhere")
        val dir = tempDir()
        val file = dir.resolve("settings.json")
        Files.writeString(file, "{\"maxMemoryMb\": 4096}")
        try {
            assumeDenialTookEffect(denyInspection(dir, file) && inspectionIsDenied(file))
            val loaded = SettingsStore.loadWithNotice(file)
            assertEquals(LauncherSettings(), loaded.settings)
            assertEquals("Settings could not be read, so defaults are in use.", loaded.notice)
        } finally {
            allowInspection(dir, file)
        }
    }

    @Test
    fun saveDoesNotReplaceASettingsFileThatCannotBeInspected() {
        assumeTrue(isWindows, "the access rights are changed with icacls, so this test is skipped elsewhere")
        val dir = tempDir()
        val file = dir.resolve("settings.json")
        val original = "{\"maxMemoryMb\": 4096}"
        Files.writeString(file, original)
        try {
            assumeDenialTookEffect(denyInspection(dir, file) && inspectionIsDenied(file))
            // The folder denial also blocks writeAtomic's listing of the folder, which runs before any write. So the save
            // fails either way. Only the inspection in save reads the settings file itself, so the failure must name it.
            val failure = assertFailsWith<FileSystemException> {
                SettingsStore.save(LauncherSettings(enableSodium = false), file)
            }
            assertEquals(file.toString(), failure.file, "save must fail on the settings file itself")
            allowInspection(dir, file)
            assertEquals(original, Files.readString(file), "the settings the player kept are still there")
        } finally {
            allowInspection(dir, file)
        }
    }
}
