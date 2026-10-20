package io.github.wellnoted.batchwise

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.data.RangeList
import io.github.wellnoted.batchwise.data.SharedProduct
import io.github.wellnoted.batchwise.data.SharedProducts
import io.github.wellnoted.batchwise.ui.Dates
import io.github.wellnoted.batchwise.ui.theme.BatchWiseTheme
import io.github.wellnoted.batchwise.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Receives a product shared from the Walmart app (or a browser) and maps it
 * to a food on the shopping list, so cart links and package rounding can use it.
 */
class ShareProductActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        setContent {
            BatchWiseTheme {
                Surface(Modifier.fillMaxSize()) {
                    ShareProductScreen(text, onDone = { message ->
                        message?.let { toast(it) }
                        finish()
                    })
                }
            }
        }
    }
}

/** A food the shared product could be for. */
private data class Target(val foodId: String, val name: String, val detail: String, val mapped: Boolean)

private class ShareModel(val shared: SharedProduct, val itemId: String?, val onList: List<Target>, val hasHousehold: Boolean)

@Composable
private fun ShareProductScreen(text: String, onDone: (String?) -> Unit) {
    val c = container()
    val scope = rememberCoroutineScope()
    val model by produceState<ShareModel?>(null, text) {
        value = withContext(Dispatchers.IO) {
            val shared = SharedProducts.parse(text)
            val itemId = shared.itemId ?: shared.url?.let { runCatching { SharedProducts.resolveItemId(it) }.getOrNull() }
            val monday = Dates.monday(Dates.today())
            val list = RangeList.build(c.store, c.catalog, monday.toString(), monday.plusDays(6).toString())
            val targets = list.list.items.filter { it.foodId != null && !it.pantryCheck }.map { i ->
                val walmartProduct = list.household.products.firstOrNull { it.foodId == i.foodId && it.storeId == "walmart" }
                Target(
                    i.foodId!!, i.name,
                    listOfNotNull(i.needed?.let(AmountFormat::format), list.storeName(i.storeId).takeIf { i.storeId != "walmart" }?.let { "bought at $it" },
                        walmartProduct?.let { "mapped: ${it.name}" }).joinToString(" · "),
                    walmartProduct != null,
                )
            }.sortedWith(compareBy({ it.mapped }, { it.name.lowercase() }))
            ShareModel(shared, itemId, targets, c.store.household()?.people?.isNotEmpty() == true)
        }
    }
    var query by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<Target?>(null) }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Map Walmart product", style = MaterialTheme.typography.headlineSmall)
        val m = model
        if (m == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.padding(4.dp)); Text("Reading the link…")
            }
            return@Column
        }
        if (m.itemId == null) {
            Text("That share doesn't include a Walmart product link BatchWise can read. Share the product page from the Walmart app or walmart.com.")
            Text(text.take(300), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { onDone(null) }) { Text("Close") }
            return@Column
        }
        Text(m.shared.name ?: "Walmart item ${m.itemId}", style = MaterialTheme.typography.titleMedium)
        Text("Item ${m.itemId}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val target = chosen
        if (target != null) {
            MapForm(m, target, onBack = { chosen = null }) { product ->
                scope.launch {
                    withContext(Dispatchers.IO) { c.store.commit("Map ${target.name} to ${product.name} at Walmart", listOf(Change.UpsertProduct(product))) }
                    onDone("Mapped ${target.name} to ${product.name}")
                }
            }
            return@Column
        }
        if (!m.hasHousehold) {
            Text("Set up BatchWise first, then share the product again.")
            OutlinedButton(onClick = { onDone(null) }) { Text("Close") }
            return@Column
        }
        Text("Which food is this for?", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(query, { query = it }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
            placeholder = { Text("Search this week's list or all foods") }, modifier = Modifier.fillMaxWidth())
        // Foods beyond this week's list, searched once typing pauses.
        val others by produceState(emptyList<Target>(), query) {
            if (query.isBlank()) { value = emptyList(); return@produceState }
            delay(250)
            value = withContext(Dispatchers.IO) {
                c.matching.matcher().rank(query, 8).filter { r -> m.onList.none { it.foodId == r.foodId } }
                    .map { Target(it.foodId, it.name, "not on this week's list", false) }
            }
        }
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val shown = m.onList.filter { t -> words.all { it in t.name.lowercase() } }
        LazyColumn(Modifier.weight(1f)) {
            if (shown.isEmpty() && others.isEmpty()) item {
                Text(if (m.onList.isEmpty()) "Nothing is planned this week. Search for the food instead." else "No matches.", style = MaterialTheme.typography.bodySmall)
            }
            items(shown + others, key = { it.foodId }) { t ->
                Column(Modifier.fillMaxWidth().clickable { chosen = t }.padding(vertical = 10.dp)) {
                    Text(t.name, style = MaterialTheme.typography.bodyLarge)
                    if (t.detail.isNotEmpty()) Text(t.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }
        TextButton(onClick = { onDone(null) }) { Text("Cancel") }
    }
}

@Composable
private fun MapForm(m: ShareModel, target: Target, onBack: () -> Unit, onSave: (Product) -> Unit) {
    var name by remember { mutableStateOf(m.shared.name ?: "") }
    var amount by remember { mutableStateOf(m.shared.size?.amount?.let(AmountFormat::decimal) ?: "") }
    var price by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf(m.shared.size?.unit ?: MeasureUnit.OZ) }
    var unitMenu by remember { mutableStateOf(false) }
    val qty = amount.toDoubleOrNull()?.takeIf { it > 0 }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("For: ${target.name}", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(name, { name = it }, label = { Text("Product name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(amount, { amount = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Package size") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
            Column {
                OutlinedButton(onClick = { unitMenu = true }) { Text(unit.symbol) }
                DropdownMenu(unitMenu, { unitMenu = false }) {
                    MeasureUnit.entries.filter { it.dimension != Dimension.COUNT || it == MeasureUnit.ITEM || it == MeasureUnit.CAN }.forEach { u ->
                        DropdownMenuItem(text = { Text(u.symbol) }, onClick = { unit = u; unitMenu = false })
                    }
                }
            }
        }
        OutlinedTextField(price, { price = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Price per package (optional)") }, singleLine = true,
            prefix = { Text("$") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        if (m.shared.size != null) Text("Size read from the product name. Check it matches the package.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = qty != null && name.isNotBlank(), onClick = {
                onSave(Product(target.foodId, "walmart", name.trim(), Quantity(qty!!, unit), sku = m.itemId, priceCents = io.github.wellnoted.batchwise.data.Money.parse(price)))
            }) { Text("Save") }
            OutlinedButton(onClick = onBack) { Text("Back") }
        }
    }
}

@Composable
private fun container(): AppContainer = androidx.compose.ui.platform.LocalContext.current.container
