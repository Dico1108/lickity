package dev.lickity.launcher

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Typeface
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.lickity.launcher.config.Look
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle

/** The buttons of the simple look, and the light around the one under the pointer. */
internal val Purple = Color(0xFF431A80)
internal val PurpleLit = Color(0xFF5A27A6)
private val PurpleGlow = Color(0xFFA066FF)

/** The simple look: black everywhere, with light gray text. */
internal val SimpleColors: ColorScheme = darkColorScheme(
    primary = Color(0xFFD3D3D3),
    onPrimary = Color.Black,
    primaryContainer = Color.Black,
    onPrimaryContainer = Color(0xFFD3D3D3),
    secondaryContainer = Color(0xFF3A3A3A),
    onSecondaryContainer = Color(0xFFD3D3D3),
    background = Color.Black,
    onBackground = Color(0xFFD3D3D3),
    surface = Color.Black,
    onSurface = Color(0xFFD3D3D3),
    surfaceVariant = Color.Black,
    onSurfaceVariant = Color(0xFFA3A3A3),
    surfaceContainerHigh = Color.Black,
    surfaceContainerHighest = Color(0xFF1C1C1C),
    outline = Color(0xFF808080),
    outlineVariant = Color(0xFF333333),
    error = Color(0xFFFF9C8F),
    onError = Color.Black,
)

/** Used only on the big button of the scenery look, so the next step is always the brightest thing in the window. */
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

private val LocalLook = staticCompositionLocalOf { Look.SIMPLE }

/** True in the simple look. */
internal val isSimple: Boolean @Composable get() = LocalLook.current == Look.SIMPLE

/** Four text sizes for the whole window. The simple look uses the system's normal font for all of them. */
internal object Type {
    val title: TextStyle
        @Composable get() =
            if (isSimple) TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 32.sp)
            else TextStyle(fontFamily = SignFamily, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 36.sp)
    val heading: TextStyle
        @Composable get() =
            if (isSimple) TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 24.sp)
            else TextStyle(fontFamily = SignFamily, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp)
    val body = TextStyle(fontSize = 14.sp, lineHeight = 21.sp)
    val small = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)
}

@Composable
internal fun LickityTheme(look: Look, dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (look == Look.SIMPLE) SimpleColors else if (dark) NightColors else DayColors,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(4.dp),
            small = RoundedCornerShape(4.dp),
            medium = RoundedCornerShape(6.dp),
            large = RoundedCornerShape(6.dp),
            extraLarge = RoundedCornerShape(8.dp),
        ),
    ) {
        val keyboardUsed = remember { mutableStateOf(false) }
        CompositionLocalProvider(LocalLook provides look, LocalKeyboardUsed provides keyboardUsed, content = content)
    }
}

@Composable
internal fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = Type.heading)

@Composable
internal fun Body(text: String, modifier: Modifier = Modifier) = Text(text, modifier.widthIn(max = 620.dp), style = Type.body)

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.widthIn(max = 620.dp), style = Type.small, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun FilledAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    if (isSimple) return GlowButton(text, enabled, onClick = onClick)
    Button(onClick, enabled = enabled, shape = MaterialTheme.shapes.medium) { Text(text) }
}

@Composable
internal fun QuietAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    if (isSimple) return GlowButton(text, enabled, onClick = onClick)
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
        border = BorderStroke(1.dp, if (enabled) colors.outline else colors.outlineVariant),
    ) { Text(text) }
}

/** A small action beside other content. [wide] fills the row, with the text at its start. */
@Composable
internal fun TextAction(text: String, enabled: Boolean = true, danger: Boolean = false, wide: Boolean = false, onClick: () -> Unit) {
    if (isSimple) return GlowButton(text, enabled, if (wide) Modifier.fillMaxWidth() else Modifier, height = 32.dp, atStart = wide, onClick = onClick)
    TextButton(onClick, if (wide) Modifier.fillMaxWidth() else Modifier, enabled, if (wide) MaterialTheme.shapes.medium else ButtonDefaults.textShape) {
        Text(
            text,
            if (wide) Modifier.fillMaxWidth() else Modifier,
            color = if (danger && enabled) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
    }
}

/**
 * True while the player moves around with the keyboard. A click moves the focus too, and so does coming back to the window,
 * but neither may leave a button lit.
 */
private val LocalKeyboardUsed = compositionLocalOf { mutableStateOf(false) }

/** Keeps [LocalKeyboardUsed] up to date from what happens in this part of the window. A dialog needs its own. */
@Composable
internal fun Modifier.noticesKeyboard(): Modifier {
    val used = LocalKeyboardUsed.current
    return onPreviewKeyEvent {
        if (it.key in MOVING_KEYS) used.value = true
        false
    }.pointerInput(used) {
        awaitPointerEventScope {
            while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) used.value = false
        }
    }
}

private val MOVING_KEYS = setOf(Key.Tab, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/** Light around the control and a white outline, while the pointer or the keyboard is on it. Brightest while it is pressed. */
@Composable
private fun Modifier.glowing(touches: MutableInteractionSource, shape: Shape, enabled: Boolean): Modifier {
    val pressed by touches.collectIsPressedAsState()
    val hovered by touches.collectIsHoveredAsState()
    val focused by touches.collectIsFocusedAsState()
    val lit = enabled && (pressed || hovered || (focused && LocalKeyboardUsed.current.value))
    val light by animateFloatAsState(if (pressed) 1f else if (lit) 0.7f else 0f, tween(120))
    // Drawn over its neighbours, or the next row would cover part of the light.
    // hoverable, because a control that is off does not notice the pointer, and would stay dark when it comes on under it.
    return zIndex(light)
        .hoverable(touches)
        .dropShadow(shape) {
            radius = 14.dp.toPx()
            spread = 2.dp.toPx()
            color = PurpleGlow
            alpha = light
        }
        .border(1.5.dp, if (lit) Color.White else Color.Transparent, shape)
}

/** The button of the simple look. */
@Composable
private fun GlowButton(
    text: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 40.dp,
    minWidth: Dp = 0.dp,
    style: TextStyle = Type.body,
    atStart: Boolean = false,
    onClick: () -> Unit,
) {
    val touches = remember { MutableInteractionSource() }
    val pressed by touches.collectIsPressedAsState()
    val hovered by touches.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val face = if (!enabled) colors.surfaceContainerHighest else if (pressed || hovered) PurpleLit else Purple
    Box(
        modifier
            .glowing(touches, shape, enabled)
            .background(face, shape)
            .clickable(touches, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = height)
            .widthIn(min = minWidth)
            .padding(horizontal = if (atStart) 12.dp else 18.dp, vertical = 5.dp),
        contentAlignment = if (atStart) Alignment.CenterStart else Alignment.Center,
    ) {
        Text(text, style = style, color = if (enabled) colors.onBackground else colors.onSurfaceVariant)
    }
}

/** Makes a row or a tab that can be chosen. The simple look marks the chosen one as a button, the scenery look with [chosen]. */
@Composable
internal fun Modifier.choice(selected: Boolean, enabled: Boolean = true, role: Role = Role.Tab, chosen: Color, onSelect: () -> Unit): Modifier {
    val shape = MaterialTheme.shapes.medium
    if (!isSimple) {
        return clip(shape).background(if (selected) chosen else Color.Transparent).selectable(selected, enabled, role, onClick = onSelect)
    }
    val touches = remember { MutableInteractionSource() }
    return glowing(touches, shape, enabled)
        .background(if (selected) Purple else Color.Black, shape)
        .selectable(selected, touches, indication = null, enabled = enabled, role = role, onClick = onSelect)
}

@Composable
internal fun switchColors(): SwitchColors =
    if (!isSimple) SwitchDefaults.colors()
    else SwitchDefaults.colors(checkedTrackColor = Purple, checkedThumbColor = Color(0xFFD3D3D3), checkedBorderColor = Color(0xFF808080))

@Composable
internal fun checkboxColors(): CheckboxColors =
    if (!isSimple) CheckboxDefaults.colors() else CheckboxDefaults.colors(checkedColor = Purple, checkmarkColor = Color(0xFFD3D3D3))

/** A rectangle with one square block missing from each corner. */
private val BlockShape: Shape = GenericShape { size, _ ->
    val b = size.height / 12f
    addRect(Rect(Offset(b, 0f), Size(size.width - 2 * b, size.height)))
    addRect(Rect(Offset(0f, b), Size(size.width, size.height - 2 * b)))
}

/** The one big button. In the scenery look, it sinks onto its lower edge while pressed. */
@Composable
internal fun BigButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    if (isSimple) return GlowButton(text, enabled, height = 48.dp, minWidth = 208.dp, style = Type.heading, onClick = onClick)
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
