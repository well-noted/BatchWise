package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.data.Planning
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** What the portion sheet saves: the portion as a multiple, single-ingredient amounts (null leaves them, empty clears them), and a share of the whole recipe (null leaves it, 0 goes back to a sized portion). */
data class PortionEdit(val scale: Double, val amounts: Map<String, Quantity>?, val share: Double?)

/**
 * One sheet for how much of a meal someone has or had. The ring is the main control: drag its handle
 * round to scale the whole portion, the first lap up to 100% and a second lap in another colour up to
 * 200%. Under it, closed until asked for: each ingredient on its own, and the fixed share of a whole recipe.
 * An ingredient changed moves the ring to the new total as a part of the unchanged meal's calories.
 * Amounts are shown in the chosen unit system and saved in each line's own unit.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun PortionDialog(
    title: String, scale: Double, portion: Planning.PortionLines?, units: WeightUnits, share: Double?, wholeKcal: Double?, kcalNow: Int?,
    onDismiss: () -> Unit, onSave: (PortionEdit) -> Unit,
) {
    val lines = portion?.lines.orEmpty()
    // Everything below works in the units the amounts are shown in.
    val shown = remember(portion, units) { lines.map { l -> l.planned?.let { Measures.toEntry(it, units) } } }
    val mix = remember(portion, units) {
        PortionMix(
            lines.mapIndexed { i, l -> PortionMix.Line(shown[i]?.amount, l.kcal) },
            ((portion?.baseKcal ?: 0.0) - lines.sumOf { it.kcal }).coerceAtLeast(0.0),
        )
    }
    var s by remember { mutableStateOf(scale) }
    var ofWhole by remember { mutableStateOf(share != null) }
    var part by remember { mutableStateOf(share ?: 0.5) }
    var open by remember { mutableStateOf(false) }
    val changed = remember(portion, units) {
        mutableStateMapOf<Int, Double>().apply {
            lines.forEachIndexed { i, l -> l.had?.let { put(i, Measures.toEntry(it, units).amount) } }
        }
    }

    val value = if (ofWhole) part * s else if (mix.baseKcal > 0) mix.value(s, changed) else s
    val kcal: Double? = when {
        ofWhole -> wholeKcal?.let { it * part * s }
        mix.baseKcal > 0 -> mix.kcal(s, changed)
        else -> kcalNow?.toDouble()
    }

    fun setValue(v: Double) {
        if (ofWhole) { part = (v / s).coerceAtLeast(0.0625); return }
        if (changed.isEmpty() || mix.baseKcal <= 0) { s = v; return }
        // Lines that were changed by hand stay where they are; the rest take up the difference.
        mix.scaleFor(v, changed)?.let { s = it.coerceAtLeast(0.05) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
            PortionRing(
                value, PortionRingModel.percentText(value), kcal?.let { "about ${"%,d".format(Math.round(it))} kcal" },
                if (ofWhole) "of the whole recipe" else null, onValue = ::setValue,
                modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { setValue(PortionRingModel.nudge(value, false)) }, enabled = value > PortionRingModel.MIN + 1e-9) {
                    Icon(Icons.Outlined.Remove, "Less")
                }
                OutlinedButton(onClick = {
                    s = 1.0; changed.clear(); part = share ?: 0.5
                }) { Text(if (ofWhole) "Reset" else "Reset to 100%") }
                OutlinedButton(onClick = { setValue(PortionRingModel.nudge(value, true)) }, enabled = value < PortionRingModel.MAX - 1e-9) {
                    Icon(Icons.Outlined.Add, "More")
                }
            }

            Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Adjust ingredients", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            if (open) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("A fixed share of a recipe takes nothing from other meals", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(ofWhole, { ofWhole = it })
                }
                if (ofWhole) {
                    Text("A fixed share of the whole recipe, not sized to your calories. The day counts what it holds.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.5 to "Half", 1.0 / 3 to "A third", 0.25 to "A quarter", 1.0 to "All").forEach { (x, label) ->
                            FilterChip(Math.abs(part - x) < 0.005, { part = x }, label = { Text(label) })
                        }
                    }
                } else {
                    val measured = lines.indices.filter { shown[it] != null }
                    if (measured.isEmpty()) Text("This meal has no ingredients to change.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    measured.forEach { i ->
                        val q = shown[i]!!
                        val counted = q.unit.dimension == Dimension.COUNT
                        val step = PortionRingModel.stepFor(q.amount, counted)
                        val now = mix.amount(i, s, changed) ?: q.amount
                        fun put(v: Double) { changed[i] = if (counted) Math.round(v.coerceAtLeast(0.0)).toDouble() else Math.round(v.coerceAtLeast(0.0) * 100) / 100.0 }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(lines[i].name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (i in changed) IconButton({ changed.remove(i) }) { Icon(Icons.Outlined.Refresh, "Back to the meal's amount of ${lines[i].name}") }
                            IconButton({ put(now - step) }, enabled = now > 0) { Icon(Icons.Outlined.Remove, "Less ${lines[i].name}") }
                            Text(
                                Measures.amount(Quantity(now, q.unit), units),
                                Modifier.widthIn(min = 64.dp),
                                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                                color = if (i in changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                            IconButton({ put(now + step) }) { Icon(Icons.Outlined.Add, "More ${lines[i].name}") }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    val amounts = if (ofWhole) null else changed.entries.mapNotNull { (i, v) ->
                        val own = lines[i].planned ?: return@mapNotNull null
                        lines[i].key to Measures.fromEntry(v, own.unit, units)
                    }.toMap()
                    onSave(PortionEdit(s, amounts, if (ofWhole) part else if (share != null) 0.0 else null))
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }
        }
    }
}

/**
 * A ring for a number from 0 to 200%: drag the handle round (touch anywhere on the ring). The first lap fills in
 * the primary colour; going past 100% the second lap draws over it in another. Ticks when it lands on 100%.
 * Reads as a slider to a screen reader, with the same steps as the minus and plus buttons beside it.
 */
@Composable
internal fun PortionRing(
    value: Double, percent: String, kcalText: String?, caption: String?, onValue: (Double) -> Unit, modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val current by rememberUpdatedState(value)
    val emit by rememberUpdatedState(onValue)
    var size by remember { mutableStateOf(IntSize.Zero) }
    val first = MaterialTheme.colorScheme.primary
    val second = MaterialTheme.colorScheme.tertiary
    val track = MaterialTheme.colorScheme.surfaceVariant
    val handle = MaterialTheme.colorScheme.surface

    fun touch(at: Offset) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val raw = PortionRingModel.valueAt(PortionRingModel.turnOf(at.x - c.x, at.y - c.y), current)
        val v = PortionRingModel.snap(raw)
        if (v == current) return
        if (PortionRingModel.crossedHundred(current, v)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        emit(v)
    }

    Box(
        modifier
            .aspectRatio(1f)
            .onSizeChanged { size = it }
            .pointerInput(Unit) { detectDragGestures(onDragStart = { touch(it) }) { change, _ -> change.consume(); touch(change.position) } }
            .semantics(mergeDescendants = true) {
                contentDescription = "Portion size"
                stateDescription = listOfNotNull(percent, kcalText).joinToString(", ")
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), PortionRingModel.MIN.toFloat()..PortionRingModel.MAX.toFloat(), steps = ((PortionRingModel.MAX - PortionRingModel.MIN) / PortionRingModel.STEP).roundToInt() - 1)
                setProgress("Set portion") { target -> onValue(PortionRingModel.snap(target.toDouble())); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = 26.dp.toPx()
            val inset = stroke
            val arc = Size(this.size.width - inset * 2, this.size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            fun lap(color: androidx.compose.ui.graphics.Color, fraction: Double) {
                if (fraction <= 0) return
                drawArc(color, -90f, (360 * fraction).toFloat(), false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            drawArc(track, 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
            lap(first, PortionRingModel.firstLap(value))
            lap(second, PortionRingModel.secondLap(value))
            val a = (-90 + 360 * PortionRingModel.handleTurn(value)) * PI / 180
            val r = arc.width / 2
            val centre = Offset(this.size.width / 2 + (r * cos(a)).toFloat(), this.size.height / 2 + (r * sin(a)).toFloat())
            drawCircle(handle, stroke * 0.62f, centre)
            drawCircle(if (value > 1.0) second else first, stroke * 0.62f, centre, style = Stroke(3.dp.toPx()))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(percent, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
            kcalText?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
