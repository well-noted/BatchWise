package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WaterDrop
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.Water
import io.github.wellnoted.batchwise.core.household.WaterSettings
import io.github.wellnoted.batchwise.data.ThisPhone
import io.github.wellnoted.batchwise.data.WaterLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The two containers on the water card. */
private enum class Container { GLASS, BOTTLE }

/**
 * The Day screen's water card: a glass and a bottle that each add their size
 * with one tap and fill as the day goes toward the goal, the progress, and
 * the person's settings. Long-press a container, or the undo arrow, to take
 * the last one off.
 */
@Composable
fun WaterCard(day: WaterLog.Day, name: String, imperial: Boolean, onAdd: (Double) -> Unit, onTakeOff: () -> Unit, onClear: () -> Unit, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.WaterDrop, null, tint = MaterialTheme.colorScheme.primary)
                Text(" Water", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (day.addsMl.isNotEmpty()) IconButton(onClick = onTakeOff) { Icon(Icons.AutoMirrored.Outlined.Undo, "Take the last one off") }
                if (day.addsMl.isNotEmpty()) Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreHoriz, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Clear the day's water") }, onClick = { menu = false; onClear() })
                    }
                }
                IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "$name's water settings") }
            }
            Row(Modifier.padding(end = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ContainerTile(Container.GLASS, day.settings.glassMl, day.progress, imperial, { onAdd(day.settings.glassMl) }, onTakeOff, Modifier.weight(1f))
                ContainerTile(Container.BOTTLE, day.settings.bottleMl, day.progress, imperial, { onAdd(day.settings.bottleMl) }, onTakeOff, Modifier.weight(1f))
            }
            Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator({ day.progress }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
                Row {
                    Text(Water.progress(day.totalMl, day.goalMl, imperial), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    if (day.totalMl >= day.goalMl) Text("Goal reached", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** One container: its drawing, filled as far as the day has got, its size and a + to add it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContainerTile(kind: Container, ml: Double, fill: Float, imperial: Boolean, onAdd: () -> Unit, onTakeOff: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    val what = if (kind == Container.GLASS) "glass" else "bottle"
    val size = Water.format(ml, imperial)
    Surface(
        modifier.clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClickLabel = "Add a $what", onLongClickLabel = "Take the last one off",
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onTakeOff() },
                onClick = onAdd,
            )
            .semantics { contentDescription = "Add a $what of water, $size" },
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ContainerDrawing(kind, fill, Modifier.width(36.dp).height(56.dp))
            Column(Modifier.weight(1f)) {
                Text(if (kind == Container.GLASS) "Glass" else "Bottle", style = MaterialTheme.typography.labelLarge)
                Text(size, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Surface(Modifier.size(32.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primary) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Add, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onPrimary) }
            }
        }
    }
}

/** A glass or a bottle drawn in outline, with water in the accent colour up to [fill] (0 to 1). */
@Composable
private fun ContainerDrawing(kind: Container, fill: Float, modifier: Modifier = Modifier) {
    val water = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier) {
        val shape = if (kind == Container.GLASS) glass(size) else bottle(size)
        // The water sits in the part that holds it: below the glass's rim, the bottle's body and shoulders.
        val top = size.height * if (kind == Container.GLASS) 0.12f else 0.28f
        val bottom = size.height * 0.96f
        val level = bottom - (bottom - top) * fill.coerceIn(0f, 1f)
        clipPath(shape) {
            drawRect(water.copy(alpha = 0.12f), Offset.Zero, size)
            if (fill > 0f) drawRect(water, Offset(0f, level), Size(size.width, size.height - level))
        }
        drawContainer(shape, line)
    }
}

private fun DrawScope.drawContainer(shape: Path, color: Color) = drawPath(shape, color, style = Stroke(width = 2.dp.toPx()))

/** A tumbler: wider at the rim than the base. */
private fun glass(s: Size) = Path().apply {
    moveTo(s.width * 0.06f, s.height * 0.04f)
    lineTo(s.width * 0.94f, s.height * 0.04f)
    lineTo(s.width * 0.80f, s.height * 0.96f)
    lineTo(s.width * 0.20f, s.height * 0.96f)
    close()
}

/** A bottle: a neck, rounded shoulders and a straight body. */
private fun bottle(s: Size) = Path().apply {
    val w = s.width
    val h = s.height
    moveTo(w * 0.36f, h * 0.02f)
    lineTo(w * 0.64f, h * 0.02f)
    lineTo(w * 0.64f, h * 0.16f)
    quadraticTo(w * 0.94f, h * 0.22f, w * 0.94f, h * 0.36f)
    lineTo(w * 0.94f, h * 0.90f)
    quadraticTo(w * 0.94f, h * 0.98f, w * 0.84f, h * 0.98f)
    lineTo(w * 0.16f, h * 0.98f)
    quadraticTo(w * 0.06f, h * 0.98f, w * 0.06f, h * 0.90f)
    lineTo(w * 0.06f, h * 0.36f)
    quadraticTo(w * 0.06f, h * 0.22f, w * 0.36f, h * 0.16f)
    close()
}

/**
 * "Water" in Your preferences, and the water card's gear: each member's switch,
 * daily goal and the two container sizes, in the phone's Metric or Imperial.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WaterScreen(personId: String?, onBack: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val people by rememberQuery { (store.household() ?: Household()).let { h -> ThisPhone.firstPeople(h.members(), ThisPhone.personId(store, h)) } }
    val imperial by rememberQuery { WeightUnits.of(store) == WeightUnits.OUNCES }
    var chosen by rememberSaveable { mutableStateOf(personId) }
    val who = people?.let { ps -> ps.firstOrNull { it.id == chosen } ?: ps.firstOrNull() }

    fun save(settings: WaterSettings) {
        val p = who ?: return
        scope.launch {
            val id = withContext(Dispatchers.IO) { WaterLog.setSettings(c.store, p.id, settings) }
            UndoBus.offer("Saved ${p.name}'s water settings", id)
        }
    }

    ScreenScaffold("Water", onBack) { pad ->
        val ps = people ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val metricOrNot = imperial ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (ps.isEmpty()) return@ScreenScaffold EmptyState("No one yet", "Add a person in Settings → Household first.", Modifier.padding(pad))
        val p = who!!
        val w = p.water.normalized()
        val suggested = WaterSettings.suggestedGoalMl(p.body?.weightKg)
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "A water card on the Day screen, after the meals: tap the glass or the bottle each time you drink one. Water has no calories, so it doesn't change any targets.",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                )
                if (ps.size > 1) FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ps.forEach { q -> FilterChip(q.id == p.id, { chosen = q.id }, label = { Text(q.name) }) }
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
                ListItem(
                    headlineContent = { Text("Track ${p.name}'s water") },
                    supportingContent = { Text(if (w.enabled) "On: the water card shows on ${p.name}'s days" else "Off: no water card") },
                    trailingContent = { Switch(w.enabled, { on -> save(w.copy(enabled = on)) }) },
                    modifier = Modifier.clickable { save(w.copy(enabled = !w.enabled)) },
                )
                HorizontalDivider()
                AmountSetting(
                    "Daily goal", w.goalFor(p), metricOrNot, litres = true,
                    note = if (w.goalMl == null) {
                        if (p.body != null) "Worked out from ${p.name}'s weight." else "The usual 2.5 L. Add ${p.name}'s weight in their profile for a goal that fits them."
                    } else null,
                    range = WaterSettings.MIN_GOAL..WaterSettings.MAX_GOAL,
                ) { save(w.copy(goalMl = it)) }
                if (w.goalMl != null) TextButton(onClick = { save(w.copy(goalMl = null)) }, Modifier.padding(horizontal = 8.dp)) {
                    Text("Use the suggested ${Water.format(suggested, metricOrNot)}" + if (p.body != null) ", from weight" else "")
                }
                HorizontalDivider()
                AmountSetting("Glass", w.glassMl, metricOrNot, range = WaterSettings.MIN_CONTAINER..WaterSettings.MAX_CONTAINER) { save(w.copy(glassMl = it)) }
                AmountSetting("Bottle", w.bottleMl, metricOrNot, range = WaterSettings.MIN_CONTAINER..WaterSettings.MAX_CONTAINER) { save(w.copy(bottleMl = it)) }
                if (w.glassMl != WaterSettings.DEFAULT_GLASS || w.bottleMl != WaterSettings.DEFAULT_BOTTLE) {
                    TextButton(onClick = { save(w.copy(glassMl = WaterSettings.DEFAULT_GLASS, bottleMl = WaterSettings.DEFAULT_BOTTLE)) }, Modifier.padding(horizontal = 8.dp)) {
                        Text("Back to ${Water.format(WaterSettings.DEFAULT_GLASS, metricOrNot)} and ${Water.format(WaterSettings.DEFAULT_BOTTLE, metricOrNot)}")
                    }
                }
                Text(
                    "Amounts are in ${if (metricOrNot) "fluid ounces" else "millilitres and litres"}, following Measurements in Settings → Display.",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * An amount typed in the phone's units: ml (or L when [litres]) for Metric,
 * fl oz for Imperial. Saved when it's a number in [range] that differs from what's there.
 */
@Composable
private fun AmountSetting(title: String, ml: Double, imperial: Boolean, litres: Boolean = false, note: String? = null, range: ClosedFloatingPointRange<Double>, onSave: (Double) -> Unit) {
    val unit = when { imperial -> "fl oz"; litres -> "L"; else -> "ml" }
    val perUnit = when { imperial -> Water.ML_PER_FL_OZ; litres -> 1000.0; else -> 1.0 }
    fun shown(x: Double) = (x / perUnit).let { v -> if (litres && !imperial) ((v * 100).roundToInt() / 100.0).toString().removeSuffix(".0") else v.roundToInt().toString() }
    var text by remember(ml, imperial) { mutableStateOf(shown(ml)) }
    val typed = text.replace(',', '.').toDoubleOrNull()?.let { it * perUnit }
    val fits = typed != null && typed in range
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                text, { text = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                Modifier.width(140.dp), singleLine = true, isError = text.isNotEmpty() && !fits,
                suffix = { Text(unit) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            TextButton(onClick = { typed?.let(onSave) }, enabled = fits && Math.abs(typed!! - ml) > 0.5) { Text("Save") }
        }
        if (text.isNotEmpty() && !fits) Text(
            "Between ${Water.format(range.start, imperial)} and ${Water.format(range.endInclusive, imperial)}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
        else note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
