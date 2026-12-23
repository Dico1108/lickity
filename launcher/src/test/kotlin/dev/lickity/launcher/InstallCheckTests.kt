package dev.lickity.launcher

import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.install.GameInstaller
import dev.lickity.launcher.pack.ModLoader
import dev.lickity.launcher.pack.PackManifest
import dev.lickity.launcher.runtime.JavaRuntime
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Real download check. It fetches Java 21, Minecraft 1.21.1, both mod loaders, and the pack mods from
 * their official hosts, and verifies every file against its published hash. It writes to the
 * launcher's data folder (AppPaths.dataDir), and it can take several minutes and several hundred
 * MB on first run.
 *
 * It runs only when LICKITY_INSTALL_CHECK=1 is set, so normal test runs stay offline.
 */
class InstallCheckTests {
    @Test
    fun installsFabricWithVerifiedDownloads() = installs(ModLoader.FABRIC)

    @Test
    fun installsNeoForgeWithVerifiedDownloads() = installs(ModLoader.NEOFORGE)

    private fun installs(loader: ModLoader) {
        if (System.getenv("LICKITY_INSTALL_CHECK") != "1") return

        val log: (String) -> Unit = { println("[install] $it") }
        val javaExe = JavaRuntime.ensureInstalled(log)
        assertTrue(javaExe.toFile().isFile, "Java executable missing: $javaExe")

        val installer = GameInstaller(PackManifest.load(loader), log)
        val game = installer.install(LauncherSettings(), javaExe)
        installer.installMods(LauncherSettings())
        assertTrue(GameInstaller.modsPresent(AppPaths.gameDir(loader)), "mods were not marked as installed")

        assertTrue(game.classpath.isNotEmpty(), "classpath is empty")
        val missing = game.classpath.filterNot { it.toFile().isFile }
        assertTrue(missing.isEmpty(), "classpath has missing files: $missing")
        assertTrue(game.natives.toFile().isDirectory, "natives folder missing")
        assertTrue(game.assetsDir.toFile().isDirectory, "assets folder missing")
        assertTrue(AppPaths.gameDir(loader).resolve("mods").toFile().isDirectory, "mods folder missing")
        println("[install] done: ${game.classpath.size} classpath entries")
    }
}
