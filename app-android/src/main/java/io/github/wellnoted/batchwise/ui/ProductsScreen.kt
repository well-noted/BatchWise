package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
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
@Composable
fun ProductsScreen(onBack: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var onlyMissing by rememberSaveable { mutableStateOf(true) }
    var mapping by remember { mutableStateOf<FoodProducts?>(null) }
    var routing by remember { mutableStateOf<FoodProducts?>(null) }
    val data by rememberQuery { Products.overview(store, catalog) to ((store.household() ?: Household()) to Stores.localNames(store)) }

    ScreenScaffold("Store products", onBack) { pad ->
        val (foods, extra) = data ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val (household, names) = extra
        val stores = Stores.all(household, names)
        fun storeName(id: String) = if (id == Stores.HOME) Stores.HOME_NAME else stores.firstOrNull { it.id == id }?.name ?: id
        val missing = foods.count { it.needsProduct }
        val shown = if (onlyMissing) foods.filter { it.needsProduct } else foods
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Column(Modifier.padding(16.dp)) {
                    Text("$missing of ${foods.size} foods have no product yet. A product is remembered for every future list.", style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.padding(top = 8.dp)) {
                        FilterChip(onlyMissing, { onlyMissing = !onlyMissing }, label = { Text("Only foods without a product") })
                    }
                }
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
