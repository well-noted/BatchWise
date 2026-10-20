package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.data.Matching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Change what an already-matched ingredient name means, in every recipe.
 * For wrong automatic matches, like "Water" matched to water spinach.
 */
@Composable
fun FixMatchScreen(onBack: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val names by rememberQuery { matching.matchedNames() }
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<Matching.MatchedName?>(null) }
    var target by remember { mutableStateOf<Food?>(null) }
    var busy by remember { mutableStateOf(false) }

    ScreenScaffold(if (picked == null) "Fix a match" else "Match '${picked!!.displayName}' to", onBack = { if (picked != null) { picked = null; query = "" } else onBack() }) { pad ->
        val all = names ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val p = picked
            if (p == null) {
                Text("Pick the ingredient name that's matched to the wrong food. It changes in every recipe that uses it.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(query, { query = it }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    placeholder = { Text("Ingredient name, e.g. water") }, modifier = Modifier.fillMaxWidth())
                val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
                LazyColumn(Modifier.weight(1f)) {
                    items(all.filter { m -> words.all { it in m.name || it in m.foodName.lowercase() } }.take(200), key = { it.name + "|" + it.foodId }) { m ->
                        Column(Modifier.fillMaxWidth().clickable { picked = m; query = m.displayName }.padding(vertical = 10.dp)) {
                            Text(m.displayName, style = MaterialTheme.typography.bodyLarge)
                            Text("→ ${m.foodName} · ${m.lines} lines", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                }
            } else {
                Text("Now matched to ${p.foodName} in ${p.lines} lines.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(query, { query = it }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    label = { Text("Search foods") }, modifier = Modifier.fillMaxWidth())
                val results by produceState(emptyList<Food>(), query) {
                    delay(250)
                    value = withContext(Dispatchers.IO) { c.matching.matcher().rank(query, 12).mapNotNull { c.catalog.food(it.foodId) } }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(results, key = { it.id }) { f ->
                        Column(Modifier.fillMaxWidth().clickable(enabled = f.id != p.foodId) { target = f }.padding(vertical = 10.dp)) {
                            Text(f.name + if (f.id == p.foodId) "  (current)" else "", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${f.per100g.kcal.roundToInt()} kcal/100 g · P ${f.per100g.proteinG.roundToInt()} C ${f.per100g.carbsTotalG.roundToInt()} F ${f.per100g.fatG.roundToInt()}" + (f.category?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    val p = picked
    val t = target
    if (p != null && t != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) target = null },
            title = { Text("Change ${p.lines} lines?") },
            text = { Text("'${p.displayName}' will mean ${t.name} in every recipe, and in future imports. You can undo it from History.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val n = withContext(Dispatchers.IO) { c.matching.rematch(p.displayName, t.id) }
                        busy = false
                        target = null
                        picked = null
                        query = ""
                        context.toast("Changed '${p.displayName}' in $n recipes")
                    }
                }) { Text(if (busy) "Changing…" else "Change") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { target = null }) { Text("Cancel") } },
        )
    }
}
