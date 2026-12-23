package dev.lickity.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.modpack.InstalledPack
import dev.lickity.launcher.modpack.ManualFile
import dev.lickity.launcher.modpack.PackFile
import dev.lickity.launcher.mods.LocalMods
import dev.lickity.launcher.pack.ModLoader
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.awt.Dimension
import java.io.File
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WindowTests {
    private val pack = InstalledPack("all-the-mods-10-atm10", "All the Mods 10 - ATM10", "8.8", "1.21.1", ModLoader.NEOFORGE, "21.1.268", complete = true, files = emptyList())
    private val signedIn = WindowState(username = "Player", modsInstalled = true)

    @Test
    fun `the big button is the next thing the player needs`() {
        assertEquals(NextStep.SIGN_IN, nextStep(WindowState()))
        assertEquals(NextStep.INSTALL_MODS, nextStep(WindowState(username = "Player")))
        assertEquals(NextStep.PLAY, nextStep(signedIn))
        assertEquals(NextStep.RUNNING, nextStep(signedIn.copy(gameRunning = true)))
        assertEquals(NextStep.IMPORT_AGAIN, nextStep(signedIn.copy(modpack = pack.copy(complete = false), modsInstalled = false)))
    }

    @Test
    fun `an entry always has the same land, and imported packs never get the land of Lickity's own entries`() {
        fun outline(land: Landscape) = (0 until 80).map { land.height(Landscape.Layer.MIDDLE, it) }
        assertEquals(outline(Landscape.ofModpack(pack.id)), outline(Landscape.ofModpack(pack.id)))
        assertNotEquals(outline(Landscape.ofModpack("one")), outline(Landscape.ofModpack("two")))
        for (id in listOf("", "a", "polygenelubricants", "all-the-mods-10-atm10") + (0..200).map { "pack-$it" }) {
            val land = Landscape.ofModpack(id)
            assertTrue(land.biome != Biome.MAPLE && land.biome != Biome.HEATH)
            assertTrue(land.sunAt in 0f..0.9f)
            for (layer in Landscape.Layer.entries) for (column in 0..300) assertTrue(land.height(layer, column) in 0f..1f)
        }
    }

    @Test
    fun `memory is shown in GB when it is a step of the slider`() {
        assertEquals("6 GB", memoryLabel(6144))
        assertEquals("6.5 GB", memoryLabel(6656))
        assertEquals("7000 MB", memoryLabel(7000))
    }

    @Test
    fun `text can be read on every background in both modes`() {
        fun contrast(a: Color, b: Color): Float {
            val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
            return (light + 0.05f) / (dark + 0.05f)
        }
        for (colors in listOf(DayColors, NightColors)) {
            for (ground in listOf(colors.background, colors.surface, colors.surfaceVariant)) {
                for (text in listOf(colors.onBackground, colors.onSurfaceVariant, colors.primary, colors.error)) {
                    assertTrue(contrast(text, ground) >= 4.5f, "$text on $ground: ${contrast(text, ground)}")
                }
            }
            assertTrue(contrast(colors.onPrimary, colors.primary) >= 4.5f)
            assertTrue(contrast(colors.onPrimaryContainer, colors.primaryContainer) >= 4.5f)
            assertTrue(contrast(colors.onSurfaceVariant, colors.surfaceContainerHighest) >= 4.5f, "the big button while it is off")
        }
        assertTrue(contrast(OnHoney, Honey) >= 4.5f)
    }

    @Test
    fun `the window fits a small screen`() {
        assertEquals(Dimension(1080, 740), fitWindow(Dimension(1080, 740), Dimension(1920, 1040)))
        assertEquals(Dimension(1080, 672), fitWindow(Dimension(1080, 740), Dimension(1280, 672)))
    }

    /** A window whose state the test changes. It compares pictures, because a scene does not give out its text. */
    private class LiveWindow(start: WindowState, page: Page = Page.ENTRY) {
        var refreshes = 0
        var state by mutableStateOf(start)
        private val actions = object : LauncherActions by NoActions {
            override fun refreshLocalMods() { refreshes++ }
        }
        private var time = 0L
        private val scene = ImageComposeScene(1080, 700, Density(1f)) {
            LickityTheme(false) { LauncherScreen(state, actions, false, {}, page) }
        }

        fun picture(): List<Byte> {
            repeat(20) { time += 100_000_000; scene.render(time) }
            return scene.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes.toList()
        }

        fun click(x: Float, y: Float) {
            for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
                scene.sendPointerEvent(type, Offset(x, y))
                picture()
            }
            // Off the control again, so its hover colour is not in the pictures.
            scene.sendPointerEvent(PointerEventType.Move, Offset(700f, 450f))
        }

        fun scrollUp() = scene.sendPointerEvent(PointerEventType.Scroll, Offset(700f, 450f), scrollDelta = Offset(0f, -5f))
    }

    @Test
    fun `mods are listed during the sign-in at startup, and again when it ends`() {
        assumeTrue(isWindows, "drawing needs a graphics library that the Linux runner may not have")
        val window = LiveWindow(WindowState(busy = true))
        window.picture()
        assertEquals(1, window.refreshes)
        window.state = signedIn
        window.picture()
        assertEquals(2, window.refreshes)
    }

    @Test
    fun `an import shows its pack, also when that pack was already selected`() {
        assumeTrue(isWindows, "drawing needs a graphics library that the Linux runner may not have")
        val broken = signedIn.copy(modpack = pack.copy(complete = false), modpacks = listOf(pack), mods = emptyList())
        val imported = broken.copy(modpack = pack, importsDone = 1)
        val window = LiveWindow(broken, Page.ADD_MODPACK)
        val addPage = window.picture()
        window.state = broken.copy(modpack = pack)
        assertEquals(addPage, window.picture(), "nothing was imported yet")
        window.state = imported
        assertEquals(LiveWindow(imported).picture(), window.picture())
    }

    @Test
    fun `the log follows the newest line, and stays put while an older one is read`() {
        assumeTrue(isWindows, "drawing needs a graphics library that the Linux runner may not have")
        fun lines(count: Int) = (0L until count).map { LogLine(it, "Line $it") }
        val window = LiveWindow(signedIn.copy(log = lines(100)))
        window.picture()
        window.click(360f, 318f)
        val at100 = window.picture()
        window.state = signedIn.copy(log = lines(120))
        val at120 = window.picture()
        assertNotEquals(at100, at120, "the newest line is shown")

        window.scrollUp()
        val reading = window.picture()
        assertNotEquals(at120, reading, "the list scrolled up")
        window.state = signedIn.copy(log = lines(140))
        assertEquals(reading, window.picture(), "the lines being read did not move")
    }

    /** Draws the window's pages to PNG files in LICKITY_SHOTS, to look at them without starting the launcher. */
    @Test
    fun drawPages() {
        val folder = File(System.getenv("LICKITY_SHOTS") ?: return).apply { mkdirs() }
        val names = listOf("AE2", "Create-6.0.6", "Mekanism-10.7.14", "botany-pots-21.1.41", "cloth-config-15.0.140", "ftb-quests-2101.1.13", "jei-19.25.0.323", "sodium-0.6.13", "sophisticatedbackpacks-3.24.18", "waystones-21.1.24")
        val atm = pack.copy(files = (1..448).map { PackFile("mods/mod-$it.jar", "0".repeat(40), fromPack = true) })
        val mods = names.map { LocalMods.Entry("$it-neoforge.jar", enabled = true, managed = true) } +
            (1..438).map { LocalMods.Entry("zz-mod-$it.jar", enabled = true, managed = true) } +
            LocalMods.Entry("journeymap-6.0.0.jar", enabled = true, managed = false) +
            LocalMods.Entry("distanthorizons-2.3.4.jar.disabled", enabled = false, managed = false)
        val packs = listOf(atm, pack.copy(id = "cobblemon-official", name = "Cobblemon Official", version = "1.6", loader = ModLoader.FABRIC, complete = false))
        val own = LauncherSettings(loader = ModLoader.NEOFORGE)
        val atmState = signedIn.copy(status = "Installed All the Mods 10 - ATM10 8.8. It is selected in the list.", modpack = atm, modpacks = packs, mods = mods, settings = own)
        val files = listOf(ManualFile("Quark-4.1-470.jar", "https://www.curseforge.com/"), ManualFile("Supplementaries-1.21-3.1.jar", null))
        val states = mapOf(
            "first" to (WindowState(status = "Sign in to start.", canSignIn = false) to Page.ENTRY),
            "code" to (WindowState(status = "Waiting for you to approve in the browser...", busy = true, signInCode = SignInCode("KQ7WX4PD", "https://www.microsoft.com/link"), settings = own) to Page.ENTRY),
            "play" to (atmState to Page.ENTRY),
            "own" to (signedIn.copy(status = "Mods installed.", settings = own, modpacks = packs, mods = mods.take(8)) to Page.ENTRY),
            "broken" to (atmState.copy(modpack = packs[1], mods = emptyList(), status = "Could not import the modpack: The connection timed out. Check your internet connection and try again.") to Page.ENTRY),
            "add" to (atmState.copy(pendingImport = PendingImport(Path.of("a.zip"), "Cobblemon Official", files)) to Page.ADD_MODPACK),
            "settings" to (atmState.copy(settingsNotice = "Saved.") to Page.SETTINGS),
        )
        for ((name, shown) in states) for (dark in listOf(false, true)) for ((w, h) in listOf(1080 to 700, 804 to 561)) {
            val scene = ImageComposeScene(w, h, Density(1f)) {
                LickityTheme(dark) { LauncherScreen(shown.first, NoActions, dark, {}, shown.second) }
            }
            scene.render(0)
            val image = scene.render(700_000_000)
            File(folder, "$name-${if (dark) "night" else "day"}-$w.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
    }

    private object NoActions : LauncherActions {
        override fun signIn() = Unit
        override fun signOut() = Unit
        override fun installMods() = Unit
        override fun play() = Unit
        override fun selectLoader(loader: ModLoader) = Unit
        override fun selectModpack(pack: InstalledPack) = Unit
        override fun refreshLocalMods() = Unit
        override fun changeLocalMods(action: (Path, Set<String>) -> LocalMods.Result) = Unit
        override fun importAppFolder(instanceFile: Path) = Unit
        override fun importZip(zip: Path, downloads: Path) = Unit
        override fun cancelImport() = Unit
        override fun openPage(file: ManualFile) = Unit
        override fun removeModpack(pack: InstalledPack) = Unit
        override fun saveCurseForgeKey(typed: String) = Unit
        override fun removeCurseForgeKey() = Unit
        override fun updateSettings(transform: (LauncherSettings) -> LauncherSettings) = Unit
        override fun saveSettings() = Unit
    }
}
