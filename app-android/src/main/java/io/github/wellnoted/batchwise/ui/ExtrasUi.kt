package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.data.Extras
import io.github.wellnoted.batchwise.data.StoreInfo
import io.github.wellnoted.batchwise.data.Stores

/** "Add an item" at the top of the shopping list, for things no recipe needs. */
@Composable
internal fun AddItemRow(onAdd: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    fun go() { if (name.isNotBlank()) { onAdd(name.trim()); name = "" } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            name, { name = it }, Modifier.weight(1f), singleLine = true,
            placeholder = { Text("Add an item: coffee, toilet paper…") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { go() }),
        )
        IconButton(enabled = name.isNotBlank(), onClick = ::go) { Icon(Icons.Outlined.Add, "Add to the list") }
    }
}

/** Units for a hand-added item, the phone's own system first. */
private fun extraUnits(units: WeightUnits) = if (units == WeightUnits.OUNCES)
    listOf(MeasureUnit.ITEM, MeasureUnit.LB, MeasureUnit.OZ, MeasureUnit.FL_OZ, MeasureUnit.CAN, MeasureUnit.G, MeasureUnit.KG, MeasureUnit.ML, MeasureUnit.L)
else listOf(MeasureUnit.ITEM, MeasureUnit.G, MeasureUnit.KG, MeasureUnit.ML, MeasureUnit.L, MeasureUnit.CAN, MeasureUnit.LB, MeasureUnit.OZ, MeasureUnit.FL_OZ)

/** Quantity, store, note and "keep on the list" for a hand-added item. */
@Composable
internal fun AddItemDialog(name: String, stores: List<StoreInfo>, units: WeightUnits, onDismiss: () -> Unit, onSave: (ExtraItem) -> Unit) {
    var title by remember { mutableStateOf(name) }
    var amount by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf(MeasureUnit.ITEM) }
    var unitMenu by remember { mutableStateOf(false) }
    var storeId by remember { mutableStateOf<String?>(null) }
    var storeMenu by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var keep by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to the list") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Item") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(amount, { amount = it }, Modifier.weight(1f), label = { Text("How much (optional)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Box {
                        OutlinedButton(onClick = { unitMenu = true }) { Text(unit.symbol) }
                        DropdownMenu(unitMenu, { unitMenu = false }) {
                            extraUnits(units).forEach { u -> DropdownMenuItem(text = { Text(u.symbol) }, onClick = { unit = u; unitMenu = false }) }
                        }
                    }
                }
                Box {
                    OutlinedButton(onClick = { storeMenu = true }, Modifier.fillMaxWidth()) {
                        Text("Store: " + (storeId?.let { id -> stores.firstOrNull { it.id == id }?.name ?: id } ?: "where it's usually bought"))
                    }
                    DropdownMenu(storeMenu, { storeMenu = false }) {
                        DropdownMenuItem(text = { Text("Where it's usually bought") }, onClick = { storeId = null; storeMenu = false })
                        stores.forEach { s -> DropdownMenuItem(text = { Text(s.name) }, onClick = { storeId = s.id; storeMenu = false }) }
                    }
                }
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Note (optional)") }, singleLine = true,
                    placeholder = { Text("e.g. the decaf one") })
                Row(Modifier.fillMaxWidth().clickable { keep = !keep }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Keep on the list", style = MaterialTheme.typography.bodyLarge)
                        Text("For regulars: it stays after you check it off.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(keep, { keep = it })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = {
                val qty = amount.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }?.let { Quantity(it, unit) }
                onSave(ExtraItem(Extras.newId(), title.trim(), quantity = qty, storeId = storeId, note = note.trim().ifEmpty { null }, keep = keep))
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal fun storesForExtras(stores: List<StoreInfo>) = stores + StoreInfo(Stores.HOME, Stores.HOME_NAME, null)
