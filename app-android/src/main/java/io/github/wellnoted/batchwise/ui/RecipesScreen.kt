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
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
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
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.data.PlannedDrinks
import io.github.wellnoted.batchwise.data.RecipeSummary
import java.io.File

/**
 * Where the browse list was opened from: plain browsing, or picking a recipe for a slot in the week.
 * [personId] is whose a drink picked here is, when it was opened from their day.
 */
data class PickTarget(val date: String, val occasionId: String, val replacing: String? = null, val personId: String? = null)

@Composable
fun RecipesScreen(pick: PickTarget?, onOpen: (String) -> Unit, onImport: () -> Unit, onBack: (() -> Unit)? = null) {
    val all by rememberQuery { store.recipeIndex().let { it.summaries to it.groups } }
    var query by rememberSaveable { mutableStateOf("") }
    var mealPrepOnly by rememberSaveable { mutableStateOf(false) }
    var needsMatching by rememberSaveable { mutableStateOf(false) }
    var showVariants by rememberSaveable { mutableStateOf(false) }
    // Picking for a slot starts on that meal's category; "All" still lets you pick, say, a snack for lunch.
    // Adding a drink on its own starts on Drinks.
    var category by rememberSaveable {
        mutableStateOf(pick?.let { p -> if (p.occasionId == PlannedDrinks.DRINKS) MealCategory.DRINK else MealCategory.entries.firstOrNull { p.occasionId in it.occasions } })
    }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    // Picking recipes to share as a file; only when browsing, not when filling a slot.
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sharing by remember { mutableStateOf<List<String>?>(null) }
    var sharingAll by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    val list = all?.first
    val groups = all?.second.orEmpty()
    val title = if (pick != null) "Pick for ${Dates.day(Dates.parse(pick.date))}" else "Recipes"
    sharing?.let { ids -> ShareRecipesDialog(ids) { sharing = null; selecting = false; selected = emptyList() } }
    if (sharingAll) ShareRecipesDialog(null) { sharingAll = false }
    androidx.activity.compose.BackHandler(selecting) { selecting = false; selected = emptyList() }
    ScreenScaffold(
        if (selecting) "${selected.size} selected" else title,
        if (selecting) ({ selecting = false; selected = emptyList() }) else onBack,
        actions = {
            if (pick == null && !list.isNullOrEmpty()) {
                if (selecting) {
                    TextButton(enabled = selected.isNotEmpty(), onClick = { sharing = selected }) { Text("Share") }
                } else {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Select recipes to share") }, onClick = { menu = false; selecting = true })
                            DropdownMenuItem(text = { Text("Share all recipes") }, onClick = { menu = false; sharingAll = true })
                        }
                    }
                }
            }
        },
    ) { pad ->
        if (list == null) return@ScreenScaffold Loading(Modifier.padding(pad))
        if (list.isEmpty()) {
            return@ScreenScaffold EmptyState(
                "No recipes yet",
                "Import recipes from a web page, a BatchWise recipe file or another app's export to get started. The recipes and photos stay on this phone.",
                Modifier.padding(pad),
            ) { Button(onClick = onImport) { Text("Import export folder") } }
        }
        val tags = remember(list) {
            list.flatMap { it.tags }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
                .filter { it != "meal-prep" && !it.startsWith("meal:") && !it.startsWith(RecipeGroups.VARIANT_TAG) }.take(12)
        }
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val versions = remember(groups) { groups.associate { it.canonical.id to it.size } }
        val shown = remember(groups, words, mealPrepOnly, needsMatching, showVariants, tag, category) {
            fun matches(r: RecipeSummary) = (!mealPrepOnly || "meal-prep" in r.tags) &&
                (!needsMatching || r.unmatchedCount > 0) &&
                (tag == null || tag in r.tags) &&
                words.all { it in r.searchText }
            groups.filter { g -> category == null || g.category == category }.flatMap { g ->
                // One row per dish: the original if it matches, else the first version that does (a search for "coconut yogurt" finds the dairy-free one).
                if (showVariants) g.members.filter(::matches)
                else listOfNotNull(g.members.firstOrNull(::matches))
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
                item { FilterChip(category == null, { category = null }, label = { Text("All") }) }
                items(MealCategory.entries) { k -> FilterChip(category == k, { category = if (category == k) null else k }, label = { Text(k.label, maxLines = 1, softWrap = false) }) }
                item { FilterChip(mealPrepOnly, { mealPrepOnly = !mealPrepOnly }, label = { Text("Meal prep") }) }
                item { FilterChip(needsMatching, { needsMatching = !needsMatching }, label = { Text("Needs matching") }) }
                item { FilterChip(showVariants, { showVariants = !showVariants }, label = { Text("Every version") }) }
                items(tags) { t -> FilterChip(tag == t, { tag = if (tag == t) null else t }, label = { Text(t) }) }
            }
            Text(
                "${shown.size} ${if (showVariants) "recipes" else "dishes"}" + if (!showVariants) " · ${list.size - groups.size} other versions grouped under their dish" else "",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.id }) { r ->
                    val on = r.id in selected
                    RecipeRow(r, versions[r.id] ?: 0, showVariants && r.id !in versions, if (selecting) on else null) {
                        if (selecting) selected = if (on) selected - r.id else selected + r.id else onOpen(r.id)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun RecipeRow(r: RecipeSummary, versions: Int, otherVersion: Boolean, checked: Boolean?, onClick: () -> Unit) {
    // Selecting highlights the row, as on the Shopping overview, rather than showing tick boxes.
    Row(
        Modifier.fillMaxWidth()
            .then(if (checked != null) Modifier.pickable(checked, androidx.compose.ui.graphics.RectangleShape, onClick) else Modifier.clickable(onClick = onClick))
            .padding(horizontal = 16.dp, vertical = 10.dp),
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
                if (versions > 1 && !otherVersion) Chip("$versions versions")
                if (otherVersion) Chip("other version")
            }
        }
        if (checked != null) PickedTick(checked)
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
