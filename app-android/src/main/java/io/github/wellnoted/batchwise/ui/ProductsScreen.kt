package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.data.FoodProducts
import io.github.wellnoted.batchwise.data.Products
import io.github.wellnoted.batchwise.data.Stores
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Every food the recipes use and what's mapped for it. Mapping is permanent:
 * a food mapped once is rounded to packages and sent to carts on every list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProductsScreen(onBack: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var onlyMissing by rememberSaveable { mutableStateOf(true) }
    var storeFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var naming by remember { mutableStateOf<String?>(null) }
    var addingFood by remember { mutableStateOf(false) } // "" adds a store, an id renames it
    var mapping by remember { mutableStateOf<FoodProducts?>(null) }
    var routing by remember { mutableStateOf<FoodProducts?>(null) }
    val data by rememberQuery { Products.overview(store, catalog) to (store.household() ?: Household()) }

    ScreenScaffold("Stores & products", onBack) { pad ->
        val (foods, extra) = data ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val household = extra
        val stores = Stores.all(household)
        fun storeName(id: String) = if (id == Stores.HOME) Stores.HOME_NAME else stores.firstOrNull { it.id == id }?.name ?: id
        fun FoodProducts.at() = if (home != null) Stores.HOME else storeId
        val missing = foods.count { it.needsProduct }
        val words = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        val shown = foods.filter { f ->
            (!onlyMissing || f.needsProduct) && (storeFilter == null || f.at() == storeFilter) && words.all { it in f.name.lowercase() }
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$missing of ${foods.size} foods have no product yet. A product and store are remembered for every future list.", style = MaterialTheme.typography.bodyMedium)
                    Text("Stores", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(storeFilter == null, { storeFilter = null }, label = { Text("All") })
                        (stores.map { it.id } + Stores.HOME).forEach { id ->
                            val n = foods.count { it.at() == id }
                            FilterChip(storeFilter == id, { storeFilter = if (storeFilter == id) null else id }, label = {
                                Text(storeName(id) + (if (id == household.routing.defaultStoreId) " (default)" else "") + " · $n")
                            })
                        }
                        AssistChip({ naming = "" }, label = { Text("Add store") }, leadingIcon = { Icon(Icons.Outlined.Add, null) })
                        AssistChip({ addingFood = true }, label = { Text("Add a food") }, leadingIcon = { Icon(Icons.Outlined.Add, null) })
                    }
                    storeFilter?.takeIf { it != Stores.HOME }?.let { id ->
                        Row {
                            TextButton(onClick = { naming = id }) { Text("Rename ${storeName(id)}") }
                            if (id != household.routing.defaultStoreId) TextButton(onClick = {
                                scope.launch {
                                    val undo = withContext(Dispatchers.IO) { Stores.setDefault(c.store, id, storeName(id)) }
                                    UndoBus.offer("${storeName(id)} is the default store", undo)
                                }
                            }) { Text("Make default") }
                        }
                    }
                    if (storeFilter != null) Text(
                        "To move a food to a store, tap Store on its row. New foods go to ${storeName(household.routing.defaultStoreId)} unless moved.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Find a food") }, singleLine = true)
                    Row {
                        FilterChip(onlyMissing, { onlyMissing = !onlyMissing }, label = { Text("Only foods without a product") })
                    }
                }
            }
            if (shown.isEmpty()) item {
                Text("No foods here.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(shown, key = { it.foodId }) { f ->
                Row(Modifier.fillMaxWidth().clickable { mapping = f }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${f.recipes} recipes · " + when {
                                f.home != null -> "from home: ${f.home.name}"
                                f.product != null -> "${storeName(f.storeId)}: ${f.product.name}" + (f.product.priceCents?.let { " · ${io.github.wellnoted.batchwise.data.Money.format(it)}" } ?: "")
                                else -> "${storeName(f.storeId)}: no product"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (f.needsProduct) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { routing = f }) { Text("Store") }
                }
                HorizontalDivider()
            }
        }

        if (addingFood) AddFoodDialog(stores, onDismiss = { addingFood = false }) { nf ->
            addingFood = false
            scope.launch {
                val undo = withContext(Dispatchers.IO) {
                    val food = nf.build(io.github.wellnoted.batchwise.data.HouseholdFoods.newId(c.store, nf.name))
                    val id = io.github.wellnoted.batchwise.data.HouseholdFoods.save(c.store, food, listOfNotNull(nf.matchName), nf.storeId)
                    if (nf.addToList) io.github.wellnoted.batchwise.data.Extras.add(c.store, c.catalog, listOf(io.github.wellnoted.batchwise.core.shopping.ExtraItem(io.github.wellnoted.batchwise.data.Extras.newId(), food.name, foodId = food.id))).second else id
                }
                query = nf.name
                onlyMissing = false
                UndoBus.offer("Added ${nf.name}" + if (nf.addToList) " to foods and the list" else "", undo)
            }
        }

        naming?.let { id ->
            var name by remember(id) { mutableStateOf(if (id.isEmpty()) "" else storeName(id)) }
            AlertDialog(
                onDismissRequest = { naming = null },
                title = { Text(if (id.isEmpty()) "Add a store" else "Rename store") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(name, { name = it }, label = { Text("Store name") }, singleLine = true)
                        if (id.isEmpty()) Text("Then tap Store on a food to buy it there, or ask the assistant to move foods.", style = MaterialTheme.typography.bodySmall)
                        else Text("Renames it for everyone in the household; its foods stay assigned.", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = {
                    TextButton(enabled = name.isNotBlank(), onClick = {
                        naming = null
                        scope.launch(Dispatchers.IO) {
                            if (id.isEmpty()) storeFilter = Stores.add(c.store, name) else Stores.rename(c.store, id, name)
                        }
                    }) { Text(if (id.isEmpty()) "Add" else "Save") }
                },
                dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } },
            )
        }

        mapping?.let { f ->
            MapProductDialog(f.asItem(), storeName(f.storeId), onDismiss = { mapping = null }) { product ->
                mapping = null
                scope.launch {
                    val id = withContext(Dispatchers.IO) { c.store.commit("Map ${f.name} to ${product.name} at ${storeName(f.storeId)}", listOf(Change.UpsertProduct(product))) }
                    UndoBus.offer("Mapped ${f.name}", id)
                }
            }
        }
        routing?.let { f ->
            val default = household.routing.defaultStoreId
            BuyAtDialog(
                f.asItem(), stores, default, onDismiss = { routing = null },
                onHome = { note ->
                    routing = null
                    scope.launch {
                        val id = withContext(Dispatchers.IO) {
                            if (note == null) c.store.commit("Buy ${f.name} again", listOf(Change.DeleteProduct(f.foodId, Stores.HOME)))
                            else c.store.commit("Have ${f.name} at home: $note", listOf(Change.UpsertProduct(Product(f.foodId, Stores.HOME, note, Quantity(1.0, MeasureUnit.ITEM)))))
                        }
                        UndoBus.offer(if (note == null) "${f.name} is bought again" else "${f.name} comes from home", id)
                    }
                },
            ) { storeId, newName ->
                routing = null
                scope.launch {
                    val id = withContext(Dispatchers.IO) {
                        val target = newName?.let { Stores.add(c.store, it) } ?: storeId ?: default
                        c.store.commit("Buy ${f.name} at ${newName ?: storeName(target)}", listOf(Change.RouteFood(f.foodId, target.takeIf { it != default })))
                    }
                    UndoBus.offer("Moved ${f.name}", id)
                }
            }
        }
    }
}

/** The dialogs work on list items; a food on this screen is one with no amount. */
private fun FoodProducts.asItem() = ListItem(
    key = foodId, name = name, foodId = foodId,
    storeId = if (home != null) Stores.HOME else storeId, section = "",
    neededGrams = null, needed = null, product = home ?: product,
)
