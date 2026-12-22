package dev.lickity.launcher

import dev.lickity.launcher.install.GameInstaller
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Checks how the install decides that the mods are installed, and which jars a sync removes. Each test works in its own
 * temp folder, so none of them touches the launcher's data folder.
 */
class ModListTests {
    /** The managed list's name. The installer keeps it private, so the same name is defined here. */
    private val listName = ".lickity-managed"

    @Test
    fun modsCountAsInstalledOnlyWhenTheManagedListExists() {
        val gameDir = tempFolder()
        try {
            assertFalse(GameInstaller.modsPresent(gameDir), "no mods folder")
            Files.createDirectories(gameDir.resolve("mods"))
            assertFalse(GameInstaller.modsPresent(gameDir), "a mods folder without a list")
            Files.writeString(gameDir.resolve("mods").resolve(listName), "")
            assertTrue(GameInstaller.modsPresent(gameDir), "a folder with a list")
        } finally {
            gameDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aManagedListThatCannotBeInspectedStopsTheInstallButOnlyTheModsScreenReadsItAsAbsent() {
        assumeTrue(isWindows, "the access rights are changed with icacls, so this test is skipped elsewhere")
        val gameDir = tempFolder()
        val mods = Files.createDirectories(gameDir.resolve("mods"))
        val list = mods.resolve(listName)
        Files.writeString(list, "")
        try {
            assumeDenialTookEffect(denyInspection(mods, list) && inspectionIsDenied(list))
            // install() calls managedListExists, which throws, so the mod repair is never skipped without an error.
            assertFailsWith<IOException> { GameInstaller.managedListExists(gameDir) }
            // The mods screen only reads the state, so it shows the mods as not installed instead of failing.
            assertFalse(GameInstaller.modsPresent(gameDir), "the mods screen counts it as not installed")
        } finally {
            allowInspection(mods, list)
            gameDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aSyncRemovesOnlyTheListedJarsThatThePackNoLongerWants() {
        val gameDir = tempFolder()
        try {
            val mods = Files.createDirectories(gameDir.resolve("mods"))
            Files.writeString(mods.resolve("kept.jar"), "still in the pack")
            Files.writeString(mods.resolve("dropped.jar"), "no longer in the pack")
            Files.writeString(mods.resolve("user.jar"), "the player's own jar, never listed")
            Files.writeString(gameDir.resolve("outside.jar"), "outside the mods folder")
            val list = mods.resolve(listName)
            Files.writeString(list, "kept.jar\ndropped.jar\n../outside.jar\n\n")
            val logged = mutableListOf<String>()

            GameInstaller.removeUnlistedMods(mods, list, setOf("kept.jar")) { logged += it }

            assertFalse(Files.exists(mods.resolve("dropped.jar")), "a listed jar the pack no longer wants is removed")
            assertTrue(Files.exists(mods.resolve("kept.jar")), "a jar the pack still wants is kept")
            assertTrue(Files.exists(mods.resolve("user.jar")), "a jar the list does not name is never removed")
            assertTrue(Files.exists(gameDir.resolve("outside.jar")), "a name that leaves the mods folder is never removed")
            assertTrue(logged.contains("Removed a mod no longer in the pack: dropped.jar"), "log: $logged")
            assertTrue(logged.contains("Skipped an unexpected name in the mod list: ../outside.jar"), "log: $logged")
        } finally {
            gameDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aWantedJarUnderAnotherCaseIsKeptWhenItIsTheSameFile() {
        // Only where the folder ignores letter case (Windows, default macOS) are "Sodium.jar" and "sodium.jar" one file, so
        // removing the stale name there would delete the wanted mod.
        val gameDir = tempFolder()
        try {
            val mods = Files.createDirectories(gameDir.resolve("mods"))
            assumeTrue(ignoresLetterCase(mods), "this folder tells the two names apart, so the stale name is another file")
            Files.writeString(mods.resolve("Sodium.jar"), "the same mod under an older name")
            val list = mods.resolve(listName)
            Files.writeString(list, "Sodium.jar\n")

            GameInstaller.removeUnlistedMods(mods, list, setOf("sodium.jar")) { }

            assertTrue(Files.exists(mods.resolve("Sodium.jar")), "a jar the pack still wants under another case is kept")
        } finally {
            gameDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aStaleJarUnderAnotherCaseIsRemovedWhenItIsAnotherFile() {
        // Only where the folder tells letter case apart (Linux) is "Sodium.jar" a separate, stale file next to "sodium.jar".
        val gameDir = tempFolder()
        try {
            val mods = Files.createDirectories(gameDir.resolve("mods"))
            assumeFalse(ignoresLetterCase(mods), "this folder ignores letter case, so the two names are one file")
            Files.writeString(mods.resolve("Sodium.jar"), "the old copy")
            Files.writeString(mods.resolve("sodium.jar"), "the wanted jar")
            val list = mods.resolve(listName)
            Files.writeString(list, "Sodium.jar\n")
            val logged = mutableListOf<String>()

            GameInstaller.removeUnlistedMods(mods, list, setOf("sodium.jar")) { logged += it }

            assertFalse(Files.exists(mods.resolve("Sodium.jar")), "the old copy is removed")
            assertEquals("the wanted jar", Files.readString(mods.resolve("sodium.jar")), "the wanted jar is kept")
            assertTrue(logged.contains("Removed a mod no longer in the pack: Sodium.jar"), "log: $logged")
        } finally {
            gameDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aListedCaseVariantNeverRemovesTheWantedJar() {
        // Only "sodium.jar" is on disk. The stale name must neither delete it, nor make the check fail on a folder that has
        // no file under the stale name.
        val gameDir = tempFolder()
        try {
            val mods = Files.createDirectories(gameDir.resolve("mods"))
            Files.writeString(mods.resolve("sodium.jar"), "the wanted jar")
            val list = mods.resolve(listName)
            Files.writeString(list, "Sodium.jar\n")

            GameInstaller.removeUnlistedMods(mods, list, setOf("sodium.jar")) { }

            assertEquals("the wanted jar", Files.readString(mods.resolve("sodium.jar")), "the wanted jar is kept")
        } finally {
            gameDir.toFile().deleteRecursively()
        }
    }

    /** True when the folder finds a file again under another letter case, as Windows and default macOS folders do. */
    private fun ignoresLetterCase(folder: Path): Boolean {
        val probe = Files.createTempFile(folder, "CaseProbe", ".tmp")
        try {
            return Files.exists(folder.resolve(probe.fileName.toString().lowercase()))
        } finally {
            Files.deleteIfExists(probe)
        }
    }

    @Test
    fun aSyncWithoutAManagedListRemovesNothing() {
        val gameDir = tempFolder()
        try {
            val mods = Files.createDirectories(gameDir.resolve("mods"))
            Files.writeString(mods.resolve("user.jar"), "the player's own jar")
            GameInstaller.removeUnlistedMods(mods, mods.resolve(listName), emptySet()) { }
            assertTrue(Files.exists(mods.resolve("user.jar")))
        } finally {
            gameDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aManagedListThatCannotBeInspectedRemovesNothingAndStopsTheSync() {
        assumeTrue(isWindows, "the access rights are changed with icacls, so this test is skipped elsewhere")
        val gameDir = tempFolder()
        val mods = Files.createDirectories(gameDir.resolve("mods"))
        val list = mods.resolve(listName)
        Files.writeString(list, "dropped.jar\n")
        Files.writeString(mods.resolve("dropped.jar"), "no longer in the pack")
        try {
            assumeDenialTookEffect(denyInspection(mods, list) && inspectionIsDenied(list))
            assertFailsWith<IOException> { GameInstaller.removeUnlistedMods(mods, list, emptySet()) { } }
            assertTrue(Files.exists(mods.resolve("dropped.jar")), "nothing is removed when the list cannot be read")
        } finally {
            allowInspection(mods, list)
            gameDir.toFile().deleteRecursively()
        }
    }

    private fun tempFolder(): Path = Files.createTempDirectory("lickity-modlist")
}
