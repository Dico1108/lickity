package dev.lickity.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.config.Look
import dev.lickity.launcher.modpack.InstalledPack
import dev.lickity.launcher.modpack.ManualFile
import dev.lickity.launcher.modpack.PackFile
import dev.lickity.launcher.mods.LocalMods
import dev.lickity.launcher.pack.ModLoader
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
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
    fun `text can be read on every background in every look`() {
        fun contrast(a: Color, b: Color): Float {
            val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
            return (light + 0.05f) / (dark + 0.05f)
        }
        for (colors in listOf(SimpleColors, DayColors, NightColors)) {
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
        assertTrue(contrast(SimpleColors.onBackground, PurpleLit) >= 4.5f, "a button under the pointer")
        for (text in listOf(SimpleColors.onBackground, SimpleColors.onSurfaceVariant)) assertTrue(contrast(text, Purple) >= 4.5f, "the chosen entry")
    }

    @Test
    fun `the window fits a small screen`() {
        assertEquals(Dimension(1080, 740), fitWindow(Dimension(1080, 740), Dimension(1920, 1040)))
        assertEquals(Dimension(1080, 672), fitWindow(Dimension(1080, 740), Dimension(1280, 672)))
    }

    /** A window whose state the test changes. It compares pictures, because a scene does not give out its text. */
    private class LiveWindow(start: WindowState, page: Page = Page.ENTRY, scale: Float = 1f) {
        var refreshes = 0
        var state by mutableStateOf(start)
        private val actions = object : LauncherActions by NoActions {
            override fun refreshLocalMods() { refreshes++ }
            override fun chooseLook(look: Look, darkMode: Boolean) {
                state = state.copy(settings = state.settings.copy(look = look, darkMode = darkMode))
            }
        }
        private var time = 0L
        private val scene = ImageComposeScene((1080 * scale).toInt(), (700 * scale).toInt(), Density(scale)) {
            LickityTheme(state.settings.look, state.settings.darkMode) { LauncherScreen(state, actions, page) }
        }

        private fun image(): Image {
            repeat(20) { time += 100_000_000; scene.render(time) }
            return scene.render(time)
        }

        fun png(): ByteArray = image().encodeToData(EncodedImageFormat.PNG)!!.bytes

        fun picture(): List<Byte> = png().toList()

        /** How many pixels are pure white. */
        fun whitePixels(): Int {
            val shown = Bitmap.makeFromImage(image())
            return (0 until shown.height).sumOf { y -> (0 until shown.width).count { x -> shown.getColor(x, y) == -1 } }
        }

        @OptIn(InternalComposeUiApi::class)
        fun press(key: Key) {
            for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) {
                scene.sendKeyEvent(KeyEvent(key, type))
                picture()
            }
        }

        fun send(type: PointerEventType, x: Float, y: Float) = scene.sendPointerEvent(type, Offset(x, y))

        fun click(x: Float, y: Float) {
            for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
                send(type, x, y)
                picture()
            }
            // Off the control again, so its hover colour is not in the pictures.
            send(PointerEventType.Move, 700f, 450f)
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
        // Where the Log tab is in each look.
        for ((look, tab) in mapOf(Look.SIMPLE to Offset(375f, 128f), Look.SCENERY to Offset(360f, 318f))) {
            val start = signedIn.copy(settings = LauncherSettings(look = look))
            val window = LiveWindow(start.copy(log = lines(100)))
            window.picture()
            window.click(tab.x, tab.y)
            val at100 = window.picture()
            window.state = start.copy(log = lines(120))
            val at120 = window.picture()
            assertNotEquals(at100, at120, "the newest line is shown in $look")

            window.scrollUp()
            val reading = window.picture()
            assertNotEquals(at120, reading, "the list scrolled up in $look")
            window.state = start.copy(log = lines(140))
            assertEquals(reading, window.picture(), "the lines being read did not move in $look")
        }
    }

    @Test
    fun `a button of the simple look has a white outline under the pointer and while it is pressed, and not after`() {
        assumeTrue(isWindows, "drawing needs a graphics library that the Linux runner may not have")
        val window = LiveWindow(signedIn)
        val folder = System.getenv("LICKITY_SHOTS")?.let { File(it).apply { mkdirs() } }
        for ((name, at) in mapOf("play" to Offset(940f, 50f), "add-a-mod" to Offset(330f, 180f), "entry" to Offset(100f, 145f), "settings" to Offset(100f, 605f))) {
            val still = window.picture()
            assertEquals(0, window.whitePixels(), "nothing is lit before $name")
            window.send(PointerEventType.Move, at.x, at.y)
            folder?.let { File(it, "hover-$name.png").writeBytes(window.png()) }
            val hover = window.picture()
            assertTrue(window.whitePixels() > 100, "$name has a white outline under the pointer")
            if (name == "play") {
                window.send(PointerEventType.Press, at.x, at.y)
                folder?.let { File(it, "press-$name.png").writeBytes(window.png()) }
                assertTrue(window.whitePixels() > 100, "$name has a white outline while it is pressed")
                assertNotEquals(hover, window.picture(), "$name is brighter while it is pressed")
                window.send(PointerEventType.Release, at.x, at.y)
            }
            window.send(PointerEventType.Move, 700f, 450f)
            assertEquals(still, window.picture(), "$name is as it was once the pointer has left")
        }
    }

    @Test
    fun `the keyboard lights a button of the simple look too`() {
        assumeTrue(isWindows, "drawing needs a graphics library that the Linux runner may not have")
        val window = LiveWindow(signedIn)
        assertEquals(0, window.whitePixels())
        window.press(Key.Tab)
        assertTrue(window.whitePixels() > 100)
        window.press(Key.Enter)
        assertTrue(window.whitePixels() > 100, "the keyboard is still on it after it was used")
        window.click(100f, 95f)
        assertEquals(0, window.whitePixels(), "a click takes over from the keyboard")
    }

    @Test
    fun `a button that comes on under a still pointer lights up, and goes dark once the pointer has left`() {
        assumeTrue(isWindows, "drawing needs a graphics library that the Linux runner may not have")
        val window = LiveWindow(signedIn.copy(busy = true))
        window.picture()
        window.send(PointerEventType.Move, 940f, 50f)
        assertEquals(0, window.whitePixels(), "it is off")
        window.state = signedIn
        assertTrue(window.whitePixels() > 100, "it is on")
        for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
            window.send(type, 940f, 50f)
            window.picture()
        }
        window.send(PointerEventType.Move, 700f, 450f)
        assertEquals(0, window.whitePixels())
    }

    @Test
    fun `the rows that choose the look have a white outline at every display scale`() {
        assumeTrue(isWindows, "drawing needs a graphics library that the Linux runner may not have")
        for (scale in listOf(1f, 1.25f, 1.5f, 2f)) {
            val window = LiveWindow(signedIn, Page.SETTINGS, scale)
            assertEquals(0, window.whitePixels())
            window.send(PointerEventType.Move, 400f * scale, 205f * scale)
            assertTrue(window.whitePixels() > 1200, "at $scale: ${window.whitePixels()}")
        }
    }

    @Test
    fun `the window starts in the simple look, and the scenery look starts dark`() {
        assertEquals(Look.SIMPLE, LauncherSettings().look)
        assertTrue(LauncherSettings().darkMode)
    }

    @Test
    fun `the look is chosen on the settings page and the page stays open`() {
        assumeTrue(isWindows, "drawing needs a graphics library that the Linux runner may not have")
        val window = LiveWindow(signedIn, Page.SETTINGS)
        window.picture()
        window.click(400f, 205f)
        assertEquals(Look.SCENERY, window.state.settings.look)
        assertTrue(window.state.settings.darkMode)
        // Still on the page, so the other row can be clicked.
        window.click(400f, 150f)
        assertEquals(Look.SIMPLE, window.state.settings.look)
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
        val looks = mapOf("simple" to (Look.SIMPLE to true), "night" to (Look.SCENERY to true), "day" to (Look.SCENERY to false))
        for ((name, shown) in states) for ((lookName, look) in looks) for ((w, h) in listOf(1080 to 700, 804 to 561)) {
            val state = shown.first.copy(settings = shown.first.settings.copy(look = look.first, darkMode = look.second))
            val scene = ImageComposeScene(w, h, Density(1f)) {
                LickityTheme(look.first, look.second) { LauncherScreen(state, NoActions, shown.second) }
            }
            scene.render(0)
            val image = scene.render(700_000_000)
            File(folder, "$name-$lookName-$w.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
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
        override fun chooseLook(look: Look, darkMode: Boolean) = Unit
    }
}
