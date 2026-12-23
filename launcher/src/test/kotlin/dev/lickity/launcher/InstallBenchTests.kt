package dev.lickity.launcher

import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.install.GameInstaller
import dev.lickity.launcher.pack.ModLoader
import dev.lickity.launcher.pack.PackManifest
import dev.lickity.launcher.runtime.JavaRuntime
import java.io.File
import kotlin.test.Test

/**
 * Timing benchmark for the launcher's install path. It runs only when LICKITY_BENCH=1 is set, and
 * it appends one line per phase to the file named by LICKITY_BENCH_OUT. It needs network access on
 * a cold install. A warm run measures verification of files already on disk.
 *
 * Run from the launcher folder:
 *   $env:LICKITY_BENCH=1; $env:LICKITY_BENCH_OUT="<file>"; .\gradlew.bat cleanTest test --tests "dev.lickity.launcher.InstallBenchTests"
 */
class InstallBenchTests {
    @Test
    fun timeInstallPath() {
        if (System.getenv("LICKITY_BENCH") != "1") return
        val out = File(System.getenv("LICKITY_BENCH_OUT") ?: "install-bench.txt")
        val installer = GameInstaller(PackManifest.load(ModLoader.FABRIC)) { }
        val settings = LauncherSettings()
        val javaExe = JavaRuntime.ensureInstalled { }

        val t0 = System.nanoTime()
        installer.install(settings, javaExe)
        val installMs = (System.nanoTime() - t0) / 1_000_000

        val t1 = System.nanoTime()
        installer.installMods(settings)
        val modsMs = (System.nanoTime() - t1) / 1_000_000

        out.appendText("install_ms=$installMs mods_ms=$modsMs\n")
    }
}
