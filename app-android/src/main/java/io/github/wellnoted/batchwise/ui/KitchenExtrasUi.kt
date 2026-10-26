package io.github.wellnoted.batchwise.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.inventory.BarcodeProduct
import io.github.wellnoted.batchwise.core.inventory.CheckQuestion
import io.github.wellnoted.batchwise.core.inventory.Readiness
import io.github.wellnoted.batchwise.core.matching.IngredientMatch
import io.github.wellnoted.batchwise.data.Barcodes
import io.github.wellnoted.batchwise.data.KitchenCheck
import io.github.wellnoted.batchwise.data.NameThis
import io.github.wellnoted.batchwise.data.WhatToCook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A scanned barcode, looked up: the product from Open Food Facts, a food made from it before, or neither. */
internal class Scanned(val code: String, val product: BarcodeProduct?, val known: Food?, val offline: Boolean) {
    val name: String get() = known?.name ?: product?.displayName ?: ""
}

/** Opens Google's code scanner for product barcodes and looks the code up off the main thread. */
internal fun scanProduct(context: Context, onScanned: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { code -> code.rawValue?.let(onScanned) }
        .addOnFailureListener { context.toast("Couldn't open the scanner: ${it.message}") }
}

/** Looks up a scanned code: a household food first (works offline), then Open Food Facts. */
internal suspend fun lookUp(c: io.github.wellnoted.batchwise.AppContainer, code: String): Scanned = withContext(Dispatchers.IO) {
    Barcodes.known(c.store, code)?.let { return@withContext Scanned(code, null, it, offline = false) }
    runCatching { Barcodes.fetch(code) }.fold(
        onSuccess = { Scanned(code, it, null, offline = false) },
        onFailure = { Scanned(code, null, null, offline = true) },
    )
}

/** "Quick check": the inventory check's few questions, each answered with a tap. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun CheckCard(questions: List<CheckQuestion>, modifier: Modifier = Modifier) {
    if (questions.isEmpty()) return
    val c = appContainer()
    val scope = rememberCoroutineScope()
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Quick check", style = MaterialTheme.typography.titleMedium)
            questions.forEachIndexed { i, q ->
                if (i > 0) HorizontalDivider()
                Text(q.question, style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KitchenCheck.answers(q).forEach { a ->
                        OutlinedButton(onClick = {
                            scope.launch {
                                val id = withContext(Dispatchers.IO) { c.store.commit("${q.name}: ${a.label.lowercase()}", KitchenCheck.changes(q, a, Dates.today().toString())) }
                                UndoBus.offer("${q.name}: ${a.label.lowercase()}", id)
                            }
                        }) { Text(a.label) }
                    }
                }
            }
        }
    }
}

/** "What can I cook?": recipes ready or nearly ready from what's at home, using what goes off soonest first. */
@Composable
fun WhatToCookScreen(onBack: () -> Unit, onOpenRecipe: (String) -> Unit) {
    val list by rememberQuery { WhatToCook.list(store, catalog, Dates.today().toString()) }
    ScreenScaffold("What can I cook?", onBack) { pad ->
        val l = list ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (l.isEmpty()) return@ScreenScaffold EmptyState(
            "Nothing quite ready",
            "No recipe can be made from what's in the kitchen, even missing one or two things. Add more of what you have, or link items under \"Name this\".",
            Modifier.padding(pad),
        )
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(l, key = { it.recipeId }) { r ->
                ListItem(
                    headlineContent = { Text(r.title, fontWeight = FontWeight.SemiBold) },
                    supportingContent = {
                        Column {
                            Text(
                                when (r.readiness) {
                                    Readiness.READY -> "Ready: everything's here"
                                    else -> "Missing " + r.missing.joinToString { it.name.lowercase() + (it.have?.let { h -> " (have $h)" } ?: "") }
                                },
                                color = if (r.readiness == Readiness.READY) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val soon = r.uses.filter { it.daysLeft != null && it.daysLeft!! <= 5 }
                            if (soon.isNotEmpty()) Text("Uses up " + soon.joinToString { it.name.lowercase() + " (" + daysText(it.daysLeft!!) + ")" }, style = MaterialTheme.typography.bodySmall)
                            if (r.check.isNotEmpty()) Text("Check there's enough " + r.check.joinToString { it.lowercase() }, style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    trailingContent = { r.prepMinutes?.let { Text("$it min", style = MaterialTheme.typography.labelMedium) } },
                    modifier = Modifier.clickable { onOpenRecipe(r.recipeId) },
                )
            }
        }
    }
}

private fun daysText(d: Int) = when {
    d < 0 -> "past its date"
    d == 0 -> "today"
    d == 1 -> "tomorrow"
    else -> "$d days"
}

/** "Name this": kitchen items no food matched for sure. Choosing one links every item with that name and remembers it for recipes. */
@Composable
fun NameThisScreen(onBack: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var review by remember { mutableStateOf<List<IngredientMatch>?>(null) }
    var naming by remember { mutableStateOf<IngredientMatch?>(null) }
    LaunchedEffect(Unit) { review = withContext(Dispatchers.IO) { NameThis.linkAndReview(c.store, c.matching) } }

    ScreenScaffold("Name this", onBack) { pad ->
        val r = review ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (r.isEmpty()) return@ScreenScaffold EmptyState("Everything has a name", "Every item in the kitchen is linked to a food, so lists and recipes find it.", Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "Say what each of these is, so shopping lists and recipes count them. Each choice is remembered.",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(r, key = { it.name }) { m ->
                ListItem(
                    headlineContent = { Text(m.name) },
                    supportingContent = { Text(m.candidates.firstOrNull()?.let { "Maybe ${it.name}" } ?: "No close match") },
                    modifier = Modifier.clickable { naming = m },
                )
            }
        }
        naming?.let { m ->
            NameDialog(m, onDismiss = { naming = null }) { foodId ->
                naming = null
                scope.launch {
                    val id = withContext(Dispatchers.IO) { if (foodId == null) NameThis.notFood(c.matching, m.name) else NameThis.choose(c.store, c.catalog, m.name, foodId) }
                    review = review?.filter { it.name != m.name }
                    UndoBus.offer(if (foodId == null) "${m.name} isn't food" else "Named ${m.name}", id)
                }
            }
        }
    }
}

/** Pick a food for [m]: its candidates, or search. Null means it isn't food. */
@Composable
private fun NameDialog(m: IngredientMatch, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val c = appContainer()
    var query by remember { mutableStateOf(m.name) }
    val results by produceState(emptyList<Food>(), query) {
        delay(250)
        value = withContext(Dispatchers.IO) { c.matching.matcher().rank(query, 8).mapNotNull { c.catalog.food(it.foodId) } }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What is ${m.name}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search foods") })
                LazyColumn(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    items(results, key = { it.id }) { f ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(f.id) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column {
                                Text(f.name, style = MaterialTheme.typography.bodyLarge)
                                f.category?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        dismissButton = { TextButton(onClick = { onPick(null) }) { Text("Not food") } },
    )
}
