package dev.lickity.launcher

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Typeface
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle

/** Used only on the big button, so the next step is always the brightest thing in the window. */
internal val Honey = Color(0xFFFFB81F)
internal val HoneyEdge = Color(0xFFB87800)
internal val OnHoney = Color(0xFF2B1C00)

/** Pale mist by day. */
internal val DayColors: ColorScheme = lightColorScheme(
    primary = Color(0xFF17636B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC3DEDC),
    onPrimaryContainer = Color(0xFF14262A),
    secondaryContainer = Color(0xFFBACAC7),
    onSecondaryContainer = Color(0xFF14262A),
    background = Color(0xFFEAF0EE),
    onBackground = Color(0xFF14262A),
    surface = Color(0xFFF7FAF8),
    onSurface = Color(0xFF14262A),
    surfaceVariant = Color(0xFFD9E4E1),
    onSurfaceVariant = Color(0xFF48595E),
    surfaceContainerHigh = Color(0xFFF7FAF8),
    surfaceContainerHighest = Color(0xFFCBD9D5),
    outline = Color(0xFF6F8587),
    outlineVariant = Color(0xFFBACAC7),
    error = Color(0xFFA12A2A),
    onError = Color(0xFFFFFFFF),
)

/** Deep spruce by night. */
internal val NightColors: ColorScheme = darkColorScheme(
    primary = Color(0xFF7CC7C4),
    onPrimary = Color(0xFF08272A),
    primaryContainer = Color(0xFF26505A),
    onPrimaryContainer = Color(0xFFE6F0EC),
    secondaryContainer = Color(0xFF314B52),
    onSecondaryContainer = Color(0xFFE6F0EC),
    background = Color(0xFF14262C),
    onBackground = Color(0xFFE6F0EC),
    surface = Color(0xFF1E353C),
    onSurface = Color(0xFFE6F0EC),
    surfaceVariant = Color(0xFF0E1D22),
    onSurfaceVariant = Color(0xFFA3B8B8),
    surfaceContainerHigh = Color(0xFF1E353C),
    surfaceContainerHighest = Color(0xFF2B464E),
    outline = Color(0xFF718B90),
    outlineVariant = Color(0xFF314B52),
    error = Color(0xFFFF9C8F),
    onError = Color(0xFF3B0906),
)

/**
 * The road-sign face that the system already has: Bahnschrift on Windows, DIN Alternate on macOS. Other systems use their
 * normal font. Nothing is bundled.
 */
internal val SignFamily: FontFamily by lazy {
    listOf("Bahnschrift", "DIN Alternate").firstNotNullOfOrNull { name ->
        runCatching { FontMgr.default.matchFamilyStyle(name, FontStyle.BOLD) }.getOrNull()
    }?.let { FontFamily(Typeface(it)) } ?: FontFamily.Default
}

/** Four text sizes for the whole window. */
internal object Type {
    val title: TextStyle get() = TextStyle(fontFamily = SignFamily, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 36.sp)
    val heading: TextStyle get() = TextStyle(fontFamily = SignFamily, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp)
    val body = TextStyle(fontSize = 14.sp, lineHeight = 21.sp)
    val small = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)
}

@Composable
internal fun LickityTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) NightColors else DayColors,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(4.dp),
            small = RoundedCornerShape(4.dp),
            medium = RoundedCornerShape(6.dp),
            large = RoundedCornerShape(6.dp),
            extraLarge = RoundedCornerShape(8.dp),
        ),
        content = content,
    )
}

@Composable
internal fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = Type.heading)

@Composable
internal fun Body(text: String, modifier: Modifier = Modifier) = Text(text, modifier.widthIn(max = 620.dp), style = Type.body)

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.widthIn(max = 620.dp), style = Type.small, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun FilledAction(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, enabled = enabled, shape = MaterialTheme.shapes.medium) { Text(text) }

@Composable
internal fun QuietAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
        border = BorderStroke(1.dp, if (enabled) colors.outline else colors.outlineVariant),
    ) { Text(text) }
}

/** A rectangle with one square block missing from each corner. */
private val BlockShape: Shape = GenericShape { size, _ ->
    val b = size.height / 12f
    addRect(Rect(Offset(b, 0f), Size(size.width - 2 * b, size.height)))
    addRect(Rect(Offset(0f, b), Size(size.width, size.height - 2 * b)))
}

/** The one big button. It sinks onto its lower edge while pressed. */
@Composable
internal fun BigButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val pressed by touches.collectIsPressedAsState()
    val hovered by touches.collectIsHoveredAsState()
    val focused by touches.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    val face = when {
        !enabled -> colors.surfaceContainerHighest
        hovered -> Color(0xFFFFC84D)
        else -> Honey
    }
    val edge = if (enabled) HoneyEdge else colors.outlineVariant
    val ring = if (focused) Modifier.border(2.dp, colors.onBackground, MaterialTheme.shapes.medium) else Modifier
    Box(ring.padding(5.dp)) {
        Box(
            Modifier
                .height(58.dp)
                .widthIn(min = 208.dp)
                .drawBehind {
                    // The lower edge, seen under the raised face.
                    val b = 5.dp.toPx()
                    drawRect(edge, Offset(b, b), Size(size.width - 2 * b, size.height - b))
                    drawRect(edge, Offset(0f, 2 * b), Size(size.width, size.height - 3 * b))
                }
                .clickable(touches, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        ) {
            Box(
                Modifier
                    .height(53.dp)
                    .widthIn(min = 208.dp)
                    .offset(y = if (pressed) 4.dp else 0.dp)
                    .background(face, BlockShape)
                    .padding(horizontal = 26.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text, style = Type.heading, color = if (enabled) OnHoney else colors.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}
