package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.ui.theme.Schemes
import io.github.wellnoted.batchwise.ui.theme.hex
import io.github.wellnoted.batchwise.ui.theme.parseHex
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The colour wheel's arithmetic: hue goes round the wheel (red at the right,
 * then clockwise through yellow, green and blue), strength goes from grey in
 * the middle to full at the edge, and brightness is a slider beside it.
 */
object ColorWheel {
    data class Hsv(val hue: Float, val saturation: Float, val value: Float) {
        fun color(): Color = Color.hsv(hue.mod(360f), saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f))
    }

    /** Hue and strength at a point ([dx], [dy] from the centre, y down) on a wheel of [radius]; outside the edge counts as the edge. */
    fun pick(dx: Float, dy: Float, radius: Float): Pair<Float, Float> {
        val hue = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat().let { if (it < 0) it + 360f else it }
        return hue to (hypot(dx, dy) / radius).coerceIn(0f, 1f)
    }

    /** Where [hue] and [saturation] sit, from the centre, on a wheel of [radius]. */
    fun position(hue: Float, saturation: Float, radius: Float): Offset {
        val rad = Math.toRadians(hue.toDouble())
        return Offset((cos(rad) * saturation * radius).toFloat(), (sin(rad) * saturation * radius).toFloat())
    }

    fun hsv(c: Color): Hsv {
        val max = max(c.red, max(c.green, c.blue))
        val min = min(c.red, min(c.green, c.blue))
        val d = max - min
        val hue = when {
            d == 0f -> 0f
            max == c.red -> 60f * ((c.green - c.blue) / d).mod(6f)
            max == c.green -> 60f * ((c.blue - c.red) / d + 2)
            else -> 60f * ((c.red - c.green) / d + 4)
        }
        return Hsv(hue, if (max == 0f) 0f else d / max, max)
    }

    /** The hues round the edge, for the wheel's sweep. */
    val Hues = (0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }
}

/**
 * A colour picker: a wheel for the colour and its strength, a brightness
 * slider, and a hex field, with the colour shown beside it. [onChange] runs
 * on every move so the app can take the colour at once.
 */
@Composable
fun ColorWheelPicker(initial: Color, onChange: (Color) -> Unit, modifier: Modifier = Modifier) {
    val onChangeNow by rememberUpdatedState(onChange)
    val start = remember { ColorWheel.hsv(initial) }
    var hue by remember { mutableFloatStateOf(start.hue) }
    var sat by remember { mutableFloatStateOf(start.saturation) }
    var value by remember { mutableFloatStateOf(start.value) }
    var text by remember { mutableStateOf(initial.hex()) }
    val current = ColorWheel.Hsv(hue, sat, value).color()
    fun picked() {
        val c = ColorWheel.Hsv(hue, sat, value).color()
        text = c.hex()
        onChangeNow(c)
    }
    /** A touch at [p] on the wheel, whose radius is [r]. */
    fun pickAt(p: Offset, r: Float) {
        val (h, s) = ColorWheel.pick(p.x - r, p.y - r, r)
        hue = h; sat = s; picked()
    }
    val shown = parseHex(text) ?: current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(56.dp).background(shown, RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)))
            OutlinedTextField(
                text,
                { t ->
                    text = t
                    parseHex(t)?.let { c ->
                        ColorWheel.hsv(c).let { hue = it.hue; sat = it.saturation; value = it.value }
                        onChange(c)
                    }
                },
                label = { Text("Hex code") },
                isError = parseHex(text) == null,
                supportingText = { if (parseHex(text) == null) Text("Like #1F8A4C") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        val ring = MaterialTheme.colorScheme.outline
        Canvas(
            Modifier.align(Alignment.CenterHorizontally).fillMaxWidth().widthIn(max = 260.dp).aspectRatio(1f)
                .pointerInput(Unit) { detectTapGestures { pickAt(it, size.width / 2f) } }
                .pointerInput(Unit) {
                    detectDragGestures(onDragStart = { pickAt(it, size.width / 2f) }) { change, _ -> change.consume(); pickAt(change.position, size.width / 2f) }
                },
        ) {
            val r = size.minDimension / 2
            drawCircle(Brush.sweepGradient(ColorWheel.Hues, center), r)
            drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), center, r), r)
            drawCircle(Color.Black.copy(alpha = 1f - value), r)
            drawCircle(ring, r, style = Stroke(1.dp.toPx()))
            val p = center + ColorWheel.position(hue, sat, r)
            drawCircle(current, 11.dp.toPx(), p)
            drawCircle(Schemes.onColor(current), 11.dp.toPx(), p, style = Stroke(3.dp.toPx()))
        }
        Text("Brightness", style = MaterialTheme.typography.labelLarge)
        Box(
            Modifier.fillMaxWidth().height(8.dp).background(
                Brush.horizontalGradient(listOf(Color.Black, ColorWheel.Hsv(hue, sat, 1f).color())),
                RoundedCornerShape(4.dp),
            ),
        )
        Slider(value, { value = it; picked() })
    }
}
