package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.data.StoreInfo

/** What the Add a food dialog returns: the food, plus where to buy it and whether to put it on the list now. */
internal class NewFood(val name: String, val build: (id: String) -> Food, val storeId: String?, val matchName: String?, val addToList: Boolean)

/**
 * A household food for something the USDA search can't find: a brand of
 * curry paste, a bakery's bread, or goods like toilet paper, so it can have a
 * product, a store and cart links. Nutrition is optional; leave it empty for
 * non-food goods.
 */
@Composable
internal fun AddFoodDialog(stores: List<StoreInfo>, onDismiss: () -> Unit, onSave: (NewFood) -> Unit) {
    var name by remember { mutableStateOf("") }
    var aisle by remember { mutableStateOf("") }
    var kcal by remember { mutableStateOf("") }
    var protein by remember { mutableStateOf("") }
    var carbs by remember { mutableStateOf("") }
    var fat by remember { mutableStateOf("") }
    var storeId by remember { mutableStateOf<String?>(null) }
    var storeMenu by remember { mutableStateOf(false) }
    var matchName by remember { mutableStateOf("") }
    var addToList by remember { mutableStateOf(true) }
    fun num(s: String) = s.replace(',', '.').toDoubleOrNull()
    val decimal = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a food") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("For things the food database doesn't have, including household goods like toilet paper.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                OutlinedTextField(aisle, { aisle = it }, Modifier.fillMaxWidth(), label = { Text("Aisle (optional)") }, singleLine = true, placeholder = { Text("e.g. Household") })
                Text("Per 100 g, from the label (optional; leave empty for non-food)", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(kcal, { kcal = it }, Modifier.weight(1f), label = { Text("kcal") }, singleLine = true, keyboardOptions = decimal)
                    OutlinedTextField(protein, { protein = it }, Modifier.weight(1f), label = { Text("P g") }, singleLine = true, keyboardOptions = decimal)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(carbs, { carbs = it }, Modifier.weight(1f), label = { Text("C g") }, singleLine = true, keyboardOptions = decimal)
                    OutlinedTextField(fat, { fat = it }, Modifier.weight(1f), label = { Text("F g") }, singleLine = true, keyboardOptions = decimal)
                }
                Box {
                    OutlinedButton(onClick = { storeMenu = true }, Modifier.fillMaxWidth()) {
                        Text("Store: " + (storeId?.let { id -> stores.firstOrNull { it.id == id }?.name ?: id } ?: "the default store"))
                    }
                    DropdownMenu(storeMenu, { storeMenu = false }) {
                        DropdownMenuItem(text = { Text("The default store") }, onClick = { storeId = null; storeMenu = false })
                        stores.forEach { s -> DropdownMenuItem(text = { Text(s.name) }, onClick = { storeId = s.id; storeMenu = false }) }
                    }
                }
                OutlinedTextField(matchName, { matchName = it }, Modifier.fillMaxWidth(), label = { Text("Ingredient name it stands for (optional)") }, singleLine = true,
                    supportingText = { Text("Recipe lines with this name get linked to it.") })
                Row(Modifier.fillMaxWidth().clickable { addToList = !addToList }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Put it on the shopping list now", Modifier.weight(1f))
                    Switch(addToList, { addToList = it })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                val n = name.trim()
                onSave(NewFood(n, { id ->
                    Food(
                        id = id, name = n,
                        per100g = Nutrients.of(num(kcal), num(protein), num(fat), num(carbs)),
                        storeSection = aisle.trim().ifEmpty { null },
                        source = FoodSource("user"),
                    )
                }, storeId, matchName.trim().ifEmpty { null }, addToList))
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
