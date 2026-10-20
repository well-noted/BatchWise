package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.data.RecipeSummary
import java.io.File

/** The four occasion tabs. Lunch and dinner draw from the same pool of mains. */
enum class MealKind(val label: String, val occasionId: String) {
    BREAKFAST("Breakfast", "breakfast"), LUNCH("Lunch", "lunch"), DINNER("Dinner", "dinner"), SNACK("Snack", "snack1");

    companion object {
        private val BREAKFAST_WORDS = Regex(
            """\b(oat|oats|oatmeal|porridge|pancakes?|waffles?|granola|muesli|smoothie|parfait|toast|omelet+e?|frittata|scramble|breakfast|overnight|chia|bagel|crepes?|shakshuka|hash|egg muffins?)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val SNACK_WORDS = Regex(
            """\b(bites?|balls?|bars?|energy|dip|hummus|cookies?|brownies?|snacks?|popcorn|trail mix|crackers|muffins?|fat bombs?|chips|jerky)\b""",
            RegexOption.IGNORE_CASE,
        )

        /**
         * The other app's export has no meal type, so this guesses from the
         * title. Recipes you've planned at an occasion also show under it.
         */
        fun of(title: String): MealKind? = when {
            SNACK_WORDS.containsMatchIn(title) -> SNACK
            BREAKFAST_WORDS.containsMatchIn(title) -> BREAKFAST
            else -> null // a main: lunch or dinner
        }

        fun fits(kind: MealKind, title: String): Boolean {
            val k = of(title)
            return if (kind == LUNCH || kind == DINNER) k == null else k == kind
        }
    }
}

private class HomeModel(val summaries: List<RecipeSummary>, val favorites: Set<String>, val plannedAt: Map<String, Map<String, Int>>)

@Composable
fun RecipesHome(onOpen: (String) -> Unit, onQuickAdd: (String, String) -> Unit, onSearch: () -> Unit, onImport: () -> Unit) {
    var kind by rememberSaveable { mutableStateOf(MealKind.LUNCH) }
    val model by rememberQuery {
        val plannedAt = store.planEntries("0000-01-01", "9999-12-31")
            .mapNotNull { e -> (e.source as? MealSource.FromRecipe)?.recipeId?.let { it to e.occasionId } }
            .groupBy({ it.second }, { it.first }).mapValues { (_, ids) -> ids.groupingBy { it }.eachCount() }
        HomeModel(store.summaries().filter { it.variantOf == null }, store.favorites(), plannedAt)
    }
    ScreenScaffold("Recipes", actions = { IconButton(onClick = onSearch) { Icon(Icons.Outlined.Search, "Search recipes", tint = MaterialTheme.colorScheme.primary) } }) { pad ->
        val m = model ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (m.summaries.isEmpty()) {
            return@ScreenScaffold EmptyState("No recipes yet", "Import another app's export to get started. The recipes and photos stay on this phone.", Modifier.padding(pad)) {
                Button(onClick = onImport) { Text("Import export folder") }
            }
        }
        val pool = remember(m, kind) { m.summaries.filter { MealKind.fits(kind, it.title) } }
        val byId = remember(m) { m.summaries.associateBy { it.id } }
        val planned = m.plannedAt[kind.occasionId].orEmpty().entries.sortedByDescending { it.value }.mapNotNull { byId[it.key] }
        val sections = listOf(
            "Planned for ${kind.label.lowercase()} before" to planned,
            "Favorite" to pool.filter { it.id in m.favorites } + m.summaries.filter { it.id in m.favorites && it !in pool },
            "Quick (20 min or less)" to pool.filter { (it.prepMinutes ?: 99) <= 20 }.shuffledStable(kind.ordinal),
            "Newest" to pool.sortedByDescending { it.id.removePrefix("imp-").toLongOrNull() ?: 0 },
            "Meal prep friendly" to pool.filter { "meal-prep" in it.tags }.shuffledStable(kind.ordinal + 7),
        ).filter { it.second.isNotEmpty() }

        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    MealKind.entries.forEachIndexed { i, k ->
                        SegmentedButton(kind == k, { kind = k }, SegmentedButtonDefaults.itemShape(i, MealKind.entries.size), icon = {}) {
                            Text(k.label, maxLines = 1)
                        }
                    }
                }
            }
            sections.forEach { (title, list) ->
                item {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = onSearch) { Text("View all") }
                    }
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(list.take(20), key = { "$title/${it.id}" }) { r ->
                            RecipeCard(r, onOpen = { onOpen(r.id) }, onAdd = { onQuickAdd(r.id, kind.occasionId) })
                        }
                    }
                }
            }
            item {
                Text(
                    "${pool.size} ${kind.label.lowercase()} recipes. The export has no meal types, so breakfasts and snacks are guessed from titles.",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A stable shuffle so a carousel isn't always alphabetical but doesn't jump between visits. */
private fun <T> List<T>.shuffledStable(seed: Int) = shuffled(java.util.Random(seed.toLong() * 7919))

@Composable
private fun RecipeCard(r: RecipeSummary, onOpen: () -> Unit, onAdd: () -> Unit) {
    Card(Modifier.width(260.dp).clickable(onClick = onOpen)) {
        Box {
            Surface(Modifier.fillMaxWidth().height(150.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                if (r.imagePath != null) AsyncImage(File(r.imagePath), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Restaurant, null, Modifier.size(40.dp)) }
            }
            Surface(
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(40.dp).clickable(onClick = onAdd),
                shape = CircleShape, color = MaterialTheme.colorScheme.surface,
            ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Add, "Add to plan") } }
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.height(40.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                r.prepMinutes?.let { Text("$it min", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (r.unmatchedCount > 0) Chip("needs matching", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
            }
        }
    }
}
