package dev.lickity.launcher

import dev.lickity.launcher.auth.MicrosoftAuth
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.install.InstalledGame
import dev.lickity.launcher.launch.GameLauncher
import dev.lickity.launcher.mojang.Arguments
import dev.lickity.launcher.mojang.LoaderProfile
import dev.lickity.launcher.mojang.VersionJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Builds a command line from a Mojang-shaped version document, without starting a process. */
class GameLauncherTests {
    private val json = Json { ignoreUnknownKeys = true }

    private val versionJson = """
        {
          "id": "1.21.1",
          "mainClass": "net.minecraft.client.main.Main",
          "assetIndex": {"id": "17", "url": "https://example.invalid/17.json", "sha1": "0000000000000000000000000000000000000000"},
          "assets": "17",
          "downloads": {"client": {"sha1": "0000000000000000000000000000000000000000", "url": "https://example.invalid/client.jar"}},
          "arguments": {
            "jvm": [
              {"rules":[{"action":"allow","os":{"name":"windows"}}],"value":"-XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump"},
              "-Djava.library.path=${'$'}{natives_directory}",
              "-cp",
              "${'$'}{classpath}"
            ],
            "game": [
              "--username", "${'$'}{auth_player_name}",
              "--version", "${'$'}{version_name}",
              "--gameDir", "${'$'}{game_directory}",
              "--assetsDir", "${'$'}{assets_root}",
              "--assetIndex", "${'$'}{assets_index_name}",
              "--uuid", "${'$'}{auth_uuid}",
              "--accessToken", "${'$'}{auth_access_token}",
              "--userType", "${'$'}{user_type}",
              "--versionType", "${'$'}{version_type}",
              {"rules":[{"action":"allow","features":{"has_custom_resolution":true}}],"value":["--width","${'$'}{resolution_width}"]}
            ]
          }
        }
    """.trimIndent()

    private val fabric = LoaderProfile("fabric-loader-0.20.1-1.21.1", "net.fabricmc.loader.impl.launch.knot.KnotClient")

    private fun game(loader: LoaderProfile = fabric): InstalledGame {
        val vanilla = json.decodeFromString(VersionJson.serializer(), versionJson)
        return InstalledGame(
            vanilla = vanilla,
            loader = loader,
            classpath = listOf(Path.of("libs", "a.jar"), Path.of("client.jar")),
            librariesDir = Path.of("libraries"),
            natives = Path.of("natives"),
            assetsDir = Path.of("assets"),
            gameDir = Path.of("game"),
        )
    }

    @Test
    fun commandUsesMemoryFlagsUserArgsMainClassAndResolvedArguments() {
        val settings = LauncherSettings(maxMemoryMb = 6144, jvmArgs = "-XX:+UseG1GC -XX:MaxGCPauseMillis=200")
        val session = MicrosoftAuth.Session(username = "Steve", uuid = "8f5b5f5a-1c2d-4e3f-9a0b-1c2d3e4f5a6b", accessToken = "tok")

        val cmd = GameLauncher.buildCommand(Path.of("java"), game(), settings, session)

        assertTrue("-Xms6144M" in cmd)
        assertTrue("-Xmx6144M" in cmd)
        assertTrue("-XX:+UseG1GC" in cmd)
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient", cmd[cmd.indexOf("net.fabricmc.loader.impl.launch.knot.KnotClient")])
        // Mojang's game arguments come after the main class.
        val mainIndex = cmd.indexOf("net.fabricmc.loader.impl.launch.knot.KnotClient")
        assertTrue(cmd.indexOf("--username") > mainIndex)
        assertEquals("Steve", cmd[cmd.indexOf("--username") + 1])
        assertEquals("8f5b5f5a1c2d4e3f9a0b1c2d3e4f5a6b", cmd[cmd.indexOf("--uuid") + 1])
        assertEquals("tok", cmd[cmd.indexOf("--accessToken") + 1])
    }

    @Test
    fun classpathIsJoinedAndNoPlaceholderIsLeftInTheCommand() {
        val cmd = GameLauncher.buildCommand(Path.of("java"), game(), LauncherSettings(),
            MicrosoftAuth.Session("Steve", "8f5b5f5a-1c2d-4e3f-9a0b-1c2d3e4f5a6b", "tok"))
        assertFalse(cmd.any { it.contains("\${") }, "unresolved placeholder in $cmd")
        val cpIndex = cmd.indexOf("-cp")
        assertTrue(cmd[cpIndex + 1].contains("a.jar"))
        assertTrue(cmd[cpIndex + 1].contains("client.jar"))
    }

    @Test
    fun loaderArgumentsFollowMojangsAndArePlacedAroundTheMainClass() {
        fun args(vararg values: String) = values.map { JsonPrimitive(it) }
        val neoForge = LoaderProfile(
            id = "neoforge-21.1.268",
            mainClass = "cpw.mods.bootstraplauncher.BootstrapLauncher",
            arguments = Arguments(
                game = args("--launchTarget", "forgeclient"),
                jvm = args(
                    "-DignoreList=client-extra,${'$'}{version_name}.jar",
                    "-DlibraryDirectory=${'$'}{library_directory}",
                    "-p",
                    "${'$'}{library_directory}/a.jar${'$'}{classpath_separator}${'$'}{library_directory}/b.jar",
                ),
            ),
        )
        val cmd = GameLauncher.buildCommand(Path.of("java"), game(neoForge), LauncherSettings(),
            MicrosoftAuth.Session("Steve", "8f5b5f5a-1c2d-4e3f-9a0b-1c2d3e4f5a6b", "tok"))

        assertFalse(cmd.any { it.contains("\${") }, "unresolved placeholder in $cmd")
        val libraries = Path.of("libraries").toAbsolutePath().toString()
        val main = cmd.indexOf(neoForge.mainClass)
        assertTrue("-DignoreList=client-extra,neoforge-21.1.268.jar" in cmd.take(main))
        assertTrue("-DlibraryDirectory=$libraries" in cmd.take(main))
        assertEquals("$libraries/a.jar${File.pathSeparator}$libraries/b.jar", cmd[cmd.indexOf("-p") + 1])
        assertTrue(cmd.indexOf("-p") in (cmd.indexOf("-cp") + 1) until main)
        assertEquals("neoforge-21.1.268", cmd[cmd.indexOf("--version") + 1])
        assertEquals(listOf("--launchTarget", "forgeclient"), cmd.takeLast(2))
    }

    @Test
    fun featureGatedResolutionArgumentIsDropped() {
        val cmd = GameLauncher.buildCommand(Path.of("java"), game(), LauncherSettings(),
            MicrosoftAuth.Session("Steve", "8f5b5f5a-1c2d-4e3f-9a0b-1c2d3e4f5a6b", "tok"))
        assertFalse("--width" in cmd)
    }
}
