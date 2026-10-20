package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.wellnoted.batchwise.data.RecipeSummary
import java.io.File

/** Where the browse list was opened from: plain browsing, or picking a recipe for a slot in the week. */
data class PickTarget(val date: String, val occasionId: String, val replacing: String? = null)

@Composable
fun RecipesScreen(pick: PickTarget?, onOpen: (String) -> Unit, onImport: () -> Unit, onBack: (() -> Unit)? = null) {
    val all by rememberQuery { store.summaries() }
    var query by rememberSaveable { mutableStateOf("") }
    var mealPrepOnly by rememberSaveable { mutableStateOf(false) }
    var needsMatching by rememberSaveable { mutableStateOf(false) }
    var showVariants by rememberSaveable { mutableStateOf(false) }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }

    val list = all
    val title = if (pick != null) "Pick for ${Dates.day(Dates.parse(pick.date))}" else "Recipes"
    ScreenScaffold(title, onBack) { pad ->
        if (list == null) return@ScreenScaffold Loading(Modifier.padding(pad))
        if (list.isEmpty()) {
            return@ScreenScaffold EmptyState(
                "No recipes yet",
                "Import another app's export to get started. The recipes and photos stay on this phone.",
                Modifier.padding(pad),
            ) { Button(onClick = onImport) { Text("Import export folder") } }
        }
        val tags = remember(list) {
            list.flatMap { it.tags }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.filter { it != "meal-prep" }.take(12)
        }
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val shown = remember(list, words, mealPrepOnly, needsMatching, showVariants, tag) {
            list.filter { r ->
                (showVariants || r.variantOf == null) &&
                    (!mealPrepOnly || "meal-prep" in r.tags) &&
                    (!needsMatching || r.unmatchedCount > 0) &&
                    (tag == null || tag in r.tags) &&
                    words.all { it in r.searchText }
            }
        }
        Column(Modifier.fillMaxSize().padding(pad)) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                placeholder = { Text("Search titles and ingredients") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            ) {
                item { FilterChip(mealPrepOnly, { mealPrepOnly = !mealPrepOnly }, label = { Text("Meal prep") }) }
                item { FilterChip(needsMatching, { needsMatching = !needsMatching }, label = { Text("Needs matching") }) }
                item { FilterChip(showVariants, { showVariants = !showVariants }, label = { Text("Show size variants") }) }
                items(tags) { t -> FilterChip(tag == t, { tag = if (tag == t) null else t }, label = { Text(t) }) }
            }
            Text(
                "${shown.size} recipes" + if (!showVariants) " · ${list.count { it.variantOf != null }} size variants hidden" else "",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.id }) { r ->
                    RecipeRow(r) { onOpen(r.id) }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun RecipeRow(r: RecipeSummary, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RecipeThumb(r.imagePath, 64)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                r.prepMinutes?.let { Text("$it min", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (r.unmatchedCount > 0) {
                    Chip("needs matching", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                }
                if (r.variantOf != null) Chip("size variant")
            }
        }
    }
}

@Composable
fun RecipeThumb(path: String?, sizeDp: Int) {
    Surface(Modifier.size(sizeDp.dp).clip(RoundedCornerShape(10.dp)), color = MaterialTheme.colorScheme.surfaceVariant) {
        if (path != null) {
            AsyncImage(model = File(path), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Restaurant, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
