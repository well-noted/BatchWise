package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.data.AreaEdits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one control for a place: pick a storage area (Fridge, Garage freezer…), and, behind "Manage areas", add,
 * rename or remove them. [current] is the area id shown ticked; [allowUsual] adds a first row for "Usual place"
 * (picks null); [onlyType] limits the list to one type (freezing needs a freezer). Management is committed here, with undo.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AreaPickerSheet(
    title: String,
    current: String?,
    onPick: (StorageArea?) -> Unit,
    onDismiss: () -> Unit,
    allowUsual: Boolean = false,
    onlyType: StorageLocation? = null,
) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val data by rememberQuery { store.household() to store.inventory() }
    val (household, inventory) = data ?: (null to emptyList())
    val listing = AreaEdits.listing(household, inventory)
    var managing by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<StorageArea?>(null) }
    var removing by remember { mutableStateOf<AreaEdits.Listing?>(null) }

    fun commit(summary: String, changes: List<Change>) {
        scope.launch {
            val id = withContext(Dispatchers.IO) { c.store.commit(summary, changes) }
            UndoBus.offer(summary, id)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp))
            if (allowUsual) AreaRow("Usual place", "Where this kind of food normally goes", current == null) { onPick(null) }
            listing.filter { onlyType == null || it.area.type == onlyType }.forEach { l ->
                AreaRow(l.area.name, typeLabel(l.area.type) + " · " + countText(l.count), current == l.area.id) { onPick(l.area) }
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            TextButton(onClick = { managing = !managing }) {
                Text("Manage areas")
                Icon(if (managing) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            if (managing) {
                listing.forEach { l ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(l.area.name)
                            Text(typeLabel(l.area.type) + " · " + countText(l.count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { renaming = l.area }) { Text("Rename") }
                        TextButton(onClick = { removing = l }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                    }
                }
                OutlinedButton(onClick = { adding = true }) { Text("Add an area") }
            }
        }
    }

    if (adding) {
        NameDialog("Add an area", "", withType = true, onDismiss = { adding = false }) { name, type ->
            val change = AreaEdits.add(household, name, type!!)
            commit("Add storage area ${name.trim()}", listOf(change))
        }
    }
    renaming?.let { area ->
        NameDialog("Rename ${area.name}", area.name, withType = false, onDismiss = { renaming = null }) { name, _ ->
            val change = AreaEdits.rename(household, area, name)
            commit("Rename storage area ${area.name} to ${name.trim()}", listOf(change))
        }
    }
    removing?.let { l ->
        RemoveDialog(l, listing.map { it.area }.filter { it.id != l.area.id }, onDismiss = { removing = null }) { dest ->
            val changes = AreaEdits.remove(household, inventory, l.area, dest, Dates.today().toString())
            commit("Remove storage area ${l.area.name}" + (dest?.let { ", moving ${l.count} to ${it.name}" } ?: ""), changes)
        }
    }
}

private fun typeLabel(t: StorageLocation) = when (t) {
    StorageLocation.FRIDGE -> "Fridge"
    StorageLocation.FREEZER -> "Freezer"
    StorageLocation.PANTRY -> "Pantry"
    StorageLocation.OTHER -> "Elsewhere"
}

private fun countText(n: Int) = if (n == 0) "empty" else if (n == 1) "1 item" else "$n items"

@Composable
private fun AreaRow(name: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) Icon(Icons.Outlined.Check, "Selected")
    }
}

/** A name to type (and, for a new area, its type). [onOk] may throw a message, shown under the field. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun NameDialog(title: String, initial: String, withType: Boolean, onDismiss: () -> Unit, onOk: (String, StorageLocation?) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    var type by remember { mutableStateOf(if (withType) StorageLocation.FREEZER else null) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    name, { name = it; error = null }, singleLine = true, label = { Text("Name") },
                    placeholder = { Text("Garage freezer") }, isError = error != null, supportingText = error?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                )
                if (withType) {
                    Text("What kind of place is it?", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StorageLocation.entries.forEach { t -> FilterChip(type == t, { type = t }, label = { Text(typeLabel(t)) }) }
                    }
                    Text("Decides how long food keeps there, and can't change later.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                try { onOk(name, type); onDismiss() } catch (e: IllegalArgumentException) { error = e.message }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Removing an area: an empty one just goes; one with items asks where they move to. Nothing is thrown away. */
@Composable
private fun RemoveDialog(l: AreaEdits.Listing, others: List<StorageArea>, onDismiss: () -> Unit, onRemove: (StorageArea?) -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    fun go(dest: StorageArea?) {
        try { onRemove(dest); onDismiss() } catch (e: IllegalArgumentException) { error = e.message }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove ${l.area.name}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (l.count == 0) Text("It is empty.")
                else {
                    Text("${countText(l.count).replaceFirstChar { it.uppercase() }} in it. Where should they go? Moving to another kind of place freezes or thaws them.")
                    others.forEach { a -> TextButton(onClick = { go(a) }) { Text("${a.name} (${typeLabel(a.type).lowercase()})") } }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { if (l.count == 0) TextButton(onClick = { go(null) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
