package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.WorkManager
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.data.ReviewItem
import io.github.wellnoted.batchwise.importing.MatchWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Each name that needs a person, once, most-used first. Confirming applies the
 * food to every line with that name and is remembered.
 */
@Composable
fun ReviewScreen(onBack: () -> Unit, onFix: () -> Unit) {
    val context = LocalContext.current
    val queue by rememberQuery { store.reviewQueue() to store.unitProblems() }
    // This week's planned recipes that are scaled by servings or have nutrition in doubt; the shopping list points here.
    val planned by rememberQuery {
        Dates.monday(Dates.today()).let { mon -> io.github.wellnoted.batchwise.data.RangeList.build(store, catalog, mon.toString(), mon.plusDays(6).toString()).needsLinks }
    }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val passes by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(MatchWorker.UNIQUE) }.collectAsState(emptyList())
    val passRunning = passes.any { !it.state.isFinished }

    ScreenScaffold("Ingredient matches", onBack, actions = {
        TextButton(onClick = onFix) { Text("Fix a match") }
        TextButton(enabled = !passRunning, onClick = { MatchWorker.start(context) }) { Text(if (passRunning) "Matching…" else "Match again") }
    }) { pad ->
        val (items, problems) = queue ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            planned?.takeIf { it.isNotEmpty() }?.let { titles ->
                item {
                    Text(
                        "Planned this week and needing ingredient links: ${titles.joinToString()}. Link their ingredients below, or open each recipe to see why.",
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            item {
                Text(
                    if (items.isEmpty()) "Nothing to review." else "${items.count { !it.skipped }} names need a food (${items.sumOf { it.occurrences }} recipe lines). Most-used first.",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                )
            }
            items(items, key = { it.name }) { r ->
                ReviewRow(r, expanded = open == r.name, onToggle = { open = if (open == r.name) null else r.name }, onDone = { open = null })
                HorizontalDivider()
            }
            if (problems.isNotEmpty()) {
                item {
                    Text("Unit problems", Modifier.padding(start = 16.dp, top = 20.dp), style = MaterialTheme.typography.titleMedium)
                    Text(
                        "These lines are matched, but the food has no weight for their unit, so they add nothing to nutrition yet.",
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
                    )
                }
                items(problems, key = { "unit/${it.name}/${it.unit}" }) { p ->
                    Text("${p.name}: “${p.unit}” in ${p.occurrences} recipe(s)", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun ReviewRow(r: ReviewItem, expanded: Boolean, onToggle: () -> Unit, onDone: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var query by remember(r.name) { mutableStateOf(r.displayName) }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(r.displayName, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${r.occurrences} lines" + (if (r.status == "NO_CANDIDATES") " · no candidates" else "") + (if (r.skipped) " · skipped" else ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            r.candidates.firstOrNull()?.let { if (!expanded) Text(it.name, Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.bodySmall) }
        }
        if (!expanded) return@Column
        // Debounced search over the food database.
        val results by produceState<List<Food>>(emptyList(), query) {
            delay(250)
            value = withContext(Dispatchers.IO) {
                val ranked = if (query.isBlank() || query == r.displayName) r.candidates.map { it.foodId } else c.matching.matcher().rank(query, 10).map { it.foodId }
                ranked.mapNotNull(c.catalog::food)
            }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(query, { query = it }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                label = { Text("Search foods") }, modifier = Modifier.fillMaxWidth())
            results.forEach { f ->
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${f.per100g.kcal.roundToInt()} kcal/100 g · P ${f.per100g.proteinG.roundToInt()} C ${f.per100g.carbsTotalG.roundToInt()} F ${f.per100g.fatG.roundToInt()}" +
                                    (f.category?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                val id = withContext(Dispatchers.IO) { c.matching.confirm(r.displayName, f.id) }
                                busy = false
                                onDone()
                                UndoBus.offer("Matched ${r.displayName}", id)
                            }
                        }) { Text("Use") }
                    }
                }
            }
            if (results.isEmpty()) Text("No foods found. Try a simpler name.", style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = { scope.launch(Dispatchers.IO) { c.store.skipReview(r.name) }; onDone() }) { Text("Skip for now") }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val id = withContext(Dispatchers.IO) { c.matching.markNotFood(listOf(r.displayName)) }
                        busy = false
                        onDone()
                        UndoBus.offer("${r.displayName} isn't a food", id)
                    }
                }) { Text("Not a food") }
            }
        }
    }
}
