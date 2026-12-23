package dev.lickity.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lickity.launcher.pack.ModLoader
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** The colours of one kind of land. */
internal enum class Biome(
    skyTop: Long, skyLow: Long, far: Long, land: Long, grass: Long, leaves: Long, sun: Long,
) {
    MAPLE(0xFF8CC5D6, 0xFFF6DDA8, 0xFF8FA6A3, 0xFFA9572C, 0xFFD98A35, 0xFFBF4029, 0xFFFFF3CF),
    HEATH(0xFF9DB5E0, 0xFFF3D3D6, 0xFF938DBA, 0xFF557F57, 0xFF8DB36A, 0xFF9C66B3, 0xFFFFF6E6),
    COAST(0xFF6FB7D9, 0xFFD8F0EA, 0xFF76A6B8, 0xFFCDAE68, 0xFFEBD79C, 0xFF3E8A5E, 0xFFFFFBE3),
    MESA(0xFF7DB6CF, 0xFFFBD9A5, 0xFFC38461, 0xFF94452C, 0xFFCF7843, 0xFF6F8C4A, 0xFFFFF1C4),
    TAIGA(0xFF9FC1D0, 0xFFE4ECE6, 0xFF86A2AD, 0xFF3F6B5C, 0xFF6A9B83, 0xFF28503F, 0xFFFFFFFF),
    DUSK(0xFF514F8C, 0xFFF0A58C, 0xFF7A5F96, 0xFF4A3A66, 0xFF80608F, 0xFFC4536A, 0xFFFFE0B8),
    ;

    val skyTop = Color(skyTop)
    val skyLow = Color(skyLow)
    val far = Color(far)
    val land = Color(land)
    val grass = Color(grass)
    val leaves = Color(leaves)
    val sun = Color(sun)
}

/**
 * The block landscape of one entry in the list. It is worked out from [key], so an entry always has the same land and can be
 * recognized by it. The artwork is Lickity's own.
 */
internal class Landscape(key: String, val biome: Biome) {
    private val seed = key.hashCode()

    /** How far across the scene the sun stands, from 0 to 1. Kept to the right half, where the button is. */
    val sunAt: Float = 0.52f + 0.34f * chance(-1, 0)

    /** The ground's height above the bottom edge in [column], as a share of the scene's height. */
    fun height(layer: Layer, column: Int): Float {
        val a = 2 * PI * chance(-2, layer.ordinal)
        val b = 2 * PI * chance(-3, layer.ordinal)
        val wave = 0.62 * sin(column * layer.pace + a) + 0.38 * sin(column * layer.pace * 2.7 + b)
        return (layer.base + layer.rise * wave).toFloat()
    }

    fun hasTree(column: Int): Boolean = Math.floorMod(column, TREE_GAP) == (chance(-4, Math.floorDiv(column, TREE_GAP)) * (TREE_GAP - 3)).toInt() + 1

    /** A number from 0 to 1 that depends only on the seed and the two arguments. */
    private fun chance(what: Int, index: Int): Float {
        var h = seed * 31 + what * 7919 + index * 104729
        h = (h xor (h ushr 15)) * -2048144789
        h = (h xor (h ushr 13)) * -1028477387
        h = h xor (h ushr 16)
        return (h ushr 8) / 16777216f
    }

    enum class Layer(val base: Double, val rise: Double, val pace: Double) {
        FAR(0.50, 0.17, 0.085),
        MIDDLE(0.31, 0.11, 0.11),
        FRONT(0.11, 0.06, 0.07),
    }

    companion object {
        private const val TREE_GAP = 9

        fun of(loader: ModLoader): Landscape = when (loader) {
            ModLoader.NEOFORGE -> Landscape("lickity-neoforge", Biome.MAPLE)
            ModLoader.FABRIC -> Landscape("lickity-fabric", Biome.HEATH)
        }

        /** An imported pack never gets the land of Lickity's own two entries. */
        fun ofModpack(id: String): Landscape {
            val others = Biome.entries - Biome.MAPLE - Biome.HEATH
            return Landscape(id, others[Math.floorMod(id.hashCode(), others.size)])
        }
    }
}

private val NightSky = Color(0xFF0A1830)

/** Draws [landscape]. The front ground has the colour [ground], so what stands below the picture seems to rise from it. */
@Composable
internal fun LandscapeView(landscape: Landscape, night: Boolean, ground: Color, block: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier) { drawLandscape(landscape, night, ground, block.toPx()) }
}

private fun DrawScope.drawLandscape(landscape: Landscape, night: Boolean, ground: Color, blockPx: Float) {
    fun shade(color: Color, amount: Float) = if (night) lerp(color, NightSky, amount) else color
    // Whole pixels, so no gaps show between blocks.
    val b = blockPx.roundToInt().coerceAtLeast(1).toFloat()
    val columns = (size.width / b).toInt() + 1
    val rows = size.height / b
    val biome = landscape.biome

    fun blocks(column: Int, topRow: Int, wide: Int, high: Int, color: Color) =
        drawRect(color, Offset(column * b, size.height - topRow * b), Size(wide * b, high * b))

    val bands = 6
    for (band in 0 until bands) {
        val color = shade(lerp(biome.skyTop, biome.skyLow, band / (bands - 1f)), 0.72f)
        val top = (rows * 0.75f * band / bands).roundToInt() * b
        drawRect(color, Offset(0f, top), Size(size.width, size.height - top))
    }
    val sunSize = (rows / 6).roundToInt().coerceAtLeast(2)
    val sunColor = if (night) Color(0xFFDCE8EE) else biome.sun
    blocks((columns * landscape.sunAt).toInt(), (rows * 0.88f).roundToInt(), sunSize, sunSize, sunColor)

    for (column in 0 until columns) {
        val top = (landscape.height(Landscape.Layer.FAR, column) * rows).roundToInt()
        blocks(column, top, 1, top, shade(biome.far, 0.66f))
    }
    val tops = IntArray(columns) { (landscape.height(Landscape.Layer.MIDDLE, it) * rows).roundToInt().coerceAtLeast(1) }
    if (rows >= 14) {
        for (column in 0 until columns) {
            if (!landscape.hasTree(column)) continue
            val foot = tops[column]
            blocks(column, foot + 2, 1, 2, shade(lerp(biome.land, Color.Black, 0.35f), 0.6f))
            blocks(column - 1, foot + 4, 3, 2, shade(biome.leaves, 0.55f))
            blocks(column, foot + 5, 1, 1, shade(biome.leaves, 0.55f))
        }
    }
    for (column in 0 until columns) {
        blocks(column, tops[column], 1, tops[column], shade(biome.land, 0.6f))
        blocks(column, tops[column], 1, 1, shade(biome.grass, 0.55f))
    }
    for (column in 0 until columns) {
        val top = (landscape.height(Landscape.Layer.FRONT, column) * rows).roundToInt().coerceAtLeast(1)
        blocks(column, top, 1, top, ground)
    }
}

/** The window's icon: the land of Lickity's NeoForge entry. */
internal object LickityIcon : Painter() {
    override val intrinsicSize = Size(64f, 64f)
    override fun DrawScope.onDraw() =
        drawLandscape(Landscape.of(ModLoader.NEOFORGE), night = false, ground = OnHoney, blockPx = size.height / 10f)
}

private val WORDMARK = listOf(
    "X....X......X....X.........",
    "X...........X.......X......",
    "X....X..XXX.X..X.X.XXX.X..X",
    "X....X.X....X.X..X..X..X..X",
    "X....X.X....XX...X..X..X..X",
    "X....X.X....X.X..X..X..X..X",
    "XXXX.X..XXX.X..X.X..XX..XXX",
    "..........................X",
    ".......................XXX.",
)

/** The name in blocks. */
@Composable
internal fun Wordmark(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.semantics { contentDescription = "Lickity"; heading() }) {
        val b = 4.dp.toPx().roundToInt().toFloat()
        WORDMARK.forEachIndexed { y, row ->
            row.forEachIndexed { x, cell -> if (cell == 'X') drawRect(color, Offset(x * b, y * b), Size(b, b)) }
        }
    }
}
