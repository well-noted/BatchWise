package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.StoreCategoryDef
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.data.Kitchen
import kotlin.math.roundToInt

/**
 * Hides the panel as the list scrolls down and brings it back on any scroll up (the "enter always" pattern). The
 * part of the scroll the panel uses is taken from the list, so the list never moves under the panel.
 */
class PanelCollapse : NestedScrollConnection {
    private var height = 0
    var offset by mutableFloatStateOf(0f)
        private set

    fun measured(h: Int) { height = h }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (height == 0) return Offset.Zero
        val next = (offset + available.y).coerceIn(-height.toFloat(), 0f)
        val used = next - offset
        offset = next
        return Offset(0f, used)
    }
}

/**
 * The top of the Kitchen screen, under the title: how the items are laid out, the other places the kitchen leads to
 * (what can I cook, ferments and starters, Settings), and one row of category chips that filters the items.
 */
@Composable
fun KitchenPanel(
    asList: Boolean,
    onLayout: (Boolean) -> Unit,
    inProgress: Int,
    onWhatToCook: () -> Unit,
    onInProgress: () -> Unit,
    onSettings: () -> Unit,
    chips: List<Kitchen.Chip>,
    selected: String?,
    onSelect: (String?) -> Unit,
    collapse: PanelCollapse,
) {
    Surface(
        Modifier.fillMaxWidth().clipToBounds().layout { m, c ->
            val p = m.measure(c)
            collapse.measured(p.height)
            val off = collapse.offset.roundToInt()
            layout(p.width, (p.height + off).coerceAtLeast(0)) { p.placeRelative(0, off) }
        },
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    SegmentedButton(!asList, { onLayout(false) }, SegmentedButtonDefaults.itemShape(0, 2), icon = {}) {
                        Icon(Icons.Outlined.GridView, "Cards")
                    }
                    SegmentedButton(asList, { onLayout(true) }, SegmentedButtonDefaults.itemShape(1, 2), icon = {}) {
                        Icon(Icons.AutoMirrored.Outlined.ViewList, "List")
                    }
                }
                IconButton(onClick = onWhatToCook) { Icon(Icons.Outlined.Restaurant, "What can I cook?") }
                IconButton(onClick = onInProgress) {
                    BadgedBox(badge = { if (inProgress > 0) Badge { Text("$inProgress") } }) {
                        Icon(Icons.Outlined.Science, if (inProgress > 0) "Ferments and starters in progress, $inProgress" else "Ferments and starters in progress")
                    }
                }
                IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
            }
            if (chips.isNotEmpty()) CategoryChips(chips, selected, onSelect)
        }
    }
}

/** "All" and a chip for each category with items. One at a time; tapping the chosen one again clears it. */
@Composable
private fun CategoryChips(chips: List<Kitchen.Chip>, selected: String?, onSelect: (String?) -> Unit) {
    val state = rememberLazyListState()
    val total = chips.sumOf { it.count }
    LaunchedEffect(selected, chips.size) {
        val at = chips.indexOfFirst { it.id == selected }
        state.animateScrollToItem(if (at < 0) 0 else at + 1)
    }
    LazyRow(state = state, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "all") {
            FilterChip(
                selected = selected == null, onClick = { onSelect(null) }, label = { Text("All $total") },
                modifier = Modifier.semantics { contentDescription = "All categories, $total items" },
            )
        }
        itemsIndexed(chips, key = { _, c -> c.id }) { _, c ->
            FilterChip(
                selected = selected == c.id, onClick = { onSelect(if (selected == c.id) null else c.id) },
                label = { Text("${c.emoji} ${c.name} ${c.count}") },
                modifier = Modifier.semantics { contentDescription = "${c.name}, ${c.count} item${if (c.count == 1) "" else "s"}" },
            )
        }
    }
}

/** The line that stands in for the panel when a section is shown as a list ("View all") under a filter. */
@Composable
fun FilterLine(name: String, onClear: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Filtered: $name", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onClear) { Text("Clear") }
    }
}

/**
 * The item sheet's category: what it is, where that came from, and a button for a picker that overrides it
 * ("Automatic" puts it back) or makes a new household category.
 */
@Composable
fun CategoryRow(r: Kitchen.Row, categories: List<StoreCategoryDef>, household: Household?, onCommit: (String, List<Change>) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val shown = categories.firstOrNull { it.id == r.category.id }
    Text("Category", style = MaterialTheme.typography.labelLarge)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(shown?.let { "${it.emoji} ${it.name}" } ?: r.category.id)
            Text(Kitchen.categorySourceText(r.category), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { picking = true }) { Text("Change") }
    }
    if (picking) CategoryPicker(
        r, categories, household, onDismiss = { picking = false },
        onPick = { id ->
            picking = false
            val name = categories.firstOrNull { it.id == id }?.name
            onCommit(if (id == null) "${r.item.name}: automatic category" else "${r.item.name}: category $name", listOf(Kitchen.setCategory(r.item.id, id)))
        },
        onAdd = { changes, name -> picking = false; onCommit("${r.item.name}: new category $name", changes) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryPicker(
    r: Kitchen.Row, categories: List<StoreCategoryDef>, household: Household?,
    onDismiss: () -> Unit, onPick: (String?) -> Unit, onAdd: (List<Change>, String) -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Category of ${r.label}", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
            val auto = r.category.source != "override"
            PickerRow("Automatic", "Let the rules decide", null, auto) { onPick(null) }
            HorizontalDivider()
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                categories.forEach { c -> PickerRow("${c.emoji} ${c.name}", null, c.id, r.category.source == "override" && r.category.id == c.id) { onPick(c.id) } }
            }
            HorizontalDivider()
            PickerRow("Add a category…", null, null, false) { adding = true }
        }
    }
    if (adding) AddCategoryDialog(onDismiss = { adding = false }) { name, emoji ->
        val h = household ?: Household()
        runCatching { Kitchen.addCategoryChanges(h, r.item.id, name, emoji) }
            .fold({ onAdd(it, name.trim()); null }, { it.message ?: "That won't do" })
    }
}

@Composable
private fun PickerRow(title: String, subtitle: String?, id: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (selected) Text("✓", Modifier.semantics { contentDescription = "Current" }, color = MaterialTheme.colorScheme.primary)
    }
}

/** A name and an emoji for a new category. [onSave] returns what to tell the person when it won't do, or null once saved. */
@Composable
private fun AddCategoryDialog(onDismiss: () -> Unit, onSave: (String, String) -> String?) {
    var name by remember { mutableStateOf("") }
    var emoji by remember { mutableStateOf("🏷️") }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New category") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it; problem = null }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(emoji, { emoji = it; problem = null }, label = { Text("Emoji") }, singleLine = true)
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = { problem = onSave(name, emoji) }) { Text("Add and use") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
