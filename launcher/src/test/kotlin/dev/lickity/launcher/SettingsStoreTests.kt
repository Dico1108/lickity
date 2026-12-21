package dev.lickity.launcher

import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.config.SettingsStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
