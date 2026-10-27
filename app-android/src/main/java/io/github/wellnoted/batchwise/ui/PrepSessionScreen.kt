package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Scale
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.steps.Phase
import io.github.wellnoted.batchwise.data.Cook
import io.github.wellnoted.batchwise.data.Thaw
import io.github.wellnoted.batchwise.core.inventory.ThawStep
import io.github.wellnoted.batchwise.data.PlanView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.wellnoted.batchwise.core.cooking.PrepSession
import io.github.wellnoted.batchwise.core.cooking.SessionRecipe

/** A palette so each recipe's steps are easy to pick out in the timeline. */
private val RECIPE_COLORS = listOf(0xFFEF6F8E, 0xFF5AA9E6, 0xFF8CC63F, 0xFFF2A541, 0xFFB388EB, 0xFF4DB6AC).map { androidx.compose.ui.graphics.Color(it) }

/**
 * Cook several recipes at once: gather everything, prep ingredients together
 * (all the onions at once), then follow one timeline that starts the slow,
 * hands-free steps first. Each recipe has its own portion calculator.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrepSessionScreen(recipeIds: List<String>, from: String, to: String, onBack: () -> Unit, onOpenRecipe: (String) -> Unit, onOpenChat: () -> Unit = {}) {
    // Versions made during the cook ("I'm out of rice") join the session; a recipe whose meals moved to one drops out.
    var sessionIds by rememberSaveable { mutableStateOf(recipeIds) }
    val recipeIds = sessionIds
    val data by rememberQuery(recipeIds, from, to) {
        val entries = store.planEntries(from, to)
        // Core leaves cooked meals out of the session; the phone lists those recipes as ticked off.
        val portioned = entries.filter { it.cookedOn != null }.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }
            .distinct().filter { it in recipeIds }.mapNotNull(store::recipe)
            .filter { it.prep != io.github.wellnoted.batchwise.core.recipe.PrepStyle.FRESH }.map { it.title } // made fresh: core's note covers it
        val session = PrepSession.build(recipeIds, from, to, entries, store::recipe, store.household() ?: Household(), catalog)
        // Frozen things this session's meals need out of the freezer.
        val ids = session.recipes.flatMap { r -> r.entries.map { it.id } }.toSet()
        val today = Dates.today().toString()
        val thaw = if (ids.isEmpty() || to < today) emptyList()
        else Thaw.load(store, catalog, maxOf(from, today), to).steps.filter { st -> st.meals.any { it.entryId in ids } }
        SessionData(session, store.household() ?: Household(), WeightUnits.of(store), store.avatars(), portioned, thaw)
    }
    var cookNotes by remember { mutableStateOf(emptyList<String>()) }
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val done = remember { mutableStateListOf<String>() }
    var portioning by rememberSaveable { mutableStateOf<String?>(null) }
    /** Speaking to the assistant: "" for the whole session, else the recipe card the mic was on. */
    var speaking by rememberSaveable { mutableStateOf<String?>(null) }

    ScreenScaffold("Prep session", onBack, floating = { if (data != null) SpeakButton { speaking = "" } }) { pad ->
        val d = data ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val (s, household, units, avatars, portionedTitles) = d
        val color = s.recipes.mapIndexed { i, r -> r.recipe.id to RECIPE_COLORS[i % RECIPE_COLORS.size] }.toMap()
        fun tick(key: String) { if (key in done) done.remove(key) else done.add(key) }
        fun amount(q: io.github.wellnoted.batchwise.core.units.Quantity?) = q?.let { Measures.amount(it, units) }

        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 112.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                val t = s.schedule.totalMinutes
                val seq = s.schedule.sequentialMinutes
                Text(
                    "${s.recipes.size} recipe${if (s.recipes.size == 1) "" else "s"} · about ${minutes(t)}" + if (seq > t) " (${minutes(seq)} one after another)" else "",
                    style = MaterialTheme.typography.titleMedium,
                )
                s.notes.filter { !it.contains("already cooked") }.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                cookNotes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            }

            // Recipes, each with its own portion calculator.
            item { Section("Recipes") }
            items(portionedTitles, key = { "done/$it" }) { title ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                    Text("$title · portioned, containers are in the Kitchen", style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(s.recipes, key = { "r/" + it.recipe.id }) { r ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.foundation.layout.Box(
                                Modifier.padding(end = 8.dp).size(10.dp)
                                    .background(color.getValue(r.recipe.id), androidx.compose.foundation.shape.CircleShape),
                            )
                            Text(r.recipe.title, Modifier.weight(1f).clickable { onOpenRecipe(r.recipe.id) }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            androidx.compose.material3.IconButton(onClick = { speaking = r.recipe.id }) { Icon(Icons.Outlined.Mic, "Speak to the assistant about ${r.recipe.title}") }
                        }
                        Text(
                            r.shares.joinToString(" · ") { sh -> "${household.person(sh.personId)?.name ?: sh.personId} ${sh.containers}×" } +
                                " · " + r.entries.map { Dates.day(Dates.parse(it.date)) }.distinct().joinToString(),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        r.lines.forEach { l ->
                            Text("• " + listOfNotNull(amount(l.quantity), l.name, l.prep?.let { "($it)" }).joinToString(" "), style = MaterialTheme.typography.bodySmall)
                        }
                        AssistChip({ portioning = r.recipe.id }, label = { Text("Portion this recipe") }, leadingIcon = { Icon(Icons.Outlined.Scale, null) })
                    }
                }
            }

            if (d.thaw.isNotEmpty()) {
                item { Section("Take out of the freezer") }
                items(d.thaw, key = { "thaw/" + it.itemId + it.neededBy }) { ThawRow(it, household) }
            }

            // Everything to have out on the counter.
            item { Section("Gather") }
            items(s.gather, key = { "g/" + it.key }) { i ->
                CheckRow("g/" + i.key in done, { tick("g/" + i.key) }) {
                    Text(listOfNotNull(i.needed?.let { amount(it) }, i.name).joinToString(" "), style = MaterialTheme.typography.bodyMedium)
                }
            }

            // Same ingredient, several recipes: do it once.
            if (s.prep.isNotEmpty()) {
                item {
                    Section("Prep together")
                    Text("Cut and measure each ingredient once for every recipe that needs it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(s.prep, key = { "p/" + it.name }) { g ->
                    CheckRow("p/" + g.name in done, { tick("p/" + g.name) }) {
                        Column {
                            Text(g.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                            g.uses.forEach { u ->
                                Text("${u.prep}${amount(u.quantity)?.let { " · $it" } ?: ""} — ${u.recipeTitle}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }

            // One timeline across recipes.
            item {
                Section("Cook")
                Text("Slow, hands-free steps start first; the rest fits around them. Times are from when you begin.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(s.schedule.tasks, key = { "t/${it.task.recipeId}/${it.task.stepIndex}" }) { st ->
                val key = "t/${st.task.recipeId}/${st.task.stepIndex}"
                CheckRow(key in done, { tick(key) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(clock(st.start), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Text(st.task.recipeTitle, style = MaterialTheme.typography.labelMedium, color = color.getValue(st.task.recipeId), maxLines = 1)
                            if (st.task.miseEnPlace) Chip("prep")
                            if (st.task.annotation.passive) Chip("hands-free ${minutes(st.end - st.start)}")
                        }
                        Text(st.task.text, style = MaterialTheme.typography.bodyMedium, textDecoration = if (key in done) TextDecoration.LineThrough else null)
                    }
                }
            }
            if (s.schedule.excluded.isNotEmpty()) {
                item {
                    Section("Later")
                    s.schedule.excluded.forEach { t ->
                        Text("${t.recipeTitle}: ${t.text}" + if (t.annotation.phase == Phase.SERVE) " (when eating)" else " (ahead of time)", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                HorizontalDivider()
                Text("Portion each recipe when it's done: weigh the cooked batch and the calculator splits it by person. Portioned marks the meals cooked and puts the containers in the Kitchen.",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    s.recipes.forEach { r -> AssistChip({ portioning = r.recipe.id }, label = { Text("Portion ${r.recipe.title}", maxLines = 1) }, leadingIcon = { Icon(Icons.Outlined.Scale, null) }) }
                }
            }
        }

        speaking?.let { focus ->
            VoiceSheet(
                io.github.wellnoted.batchwise.agent.OnScreen.PrepSession(
                    from, to,
                    s.recipes.map { r ->
                        io.github.wellnoted.batchwise.agent.OnScreen.SessionRecipe(
                            r.recipe.id, r.recipe.title,
                            r.entries.map { e -> io.github.wellnoted.batchwise.agent.OnScreen.SessionMeal(e.id, e.date, e.occasionId, e.attendees.map { it.personId }) },
                        )
                    },
                    focus.ifEmpty { null },
                ),
                onDismiss = { speaking = null },
                onOpenChat = { speaking = null; onOpenChat() },
                onTurnDone = { saved ->
                    scope.launch {
                        val joining = withContext(Dispatchers.IO) { PrepSwaps.joining(saved, sessionIds) { id -> c.store.recipeIndex().groupOf(id)?.members?.map { it.id }.orEmpty() } }
                        if (joining.isNotEmpty()) sessionIds = sessionIds + joining
                    }
                },
                savedAction = { id, title -> "Open $title" to { speaking = null; onOpenRecipe(id) } },
            )
        }

        portioning?.let { id ->
            val r: SessionRecipe = s.recipes.firstOrNull { it.recipe.id == id } ?: return@let
            PortionCalculatorDialog(
                r.shares, { pid -> household.person(pid)?.name ?: pid }, { pid -> avatars[pid] ?: PlanView.defaultAvatar(household, pid) },
                if (r.sharesByTarget) "${r.recipe.title}: split by each person's calorie target, since it has no nutrition to portion by."
                else "${r.recipe.title}: split by each person's portion calories.",
                units, onDismiss = { portioning = null },
                save = PortionSave("Portioned") { grams, eatingNow ->
                    portioning = null
                    scope.launch {
                        val today = Dates.today().toString()
                        val plan = withContext(Dispatchers.IO) {
                            Cook.withEatingNow(Cook.plan(c.store, c.catalog, r.entries.map { it.id }, today, grams?.let { mapOf(r.recipe.id to it) }.orEmpty()), eatingNow, r.entries, today)
                        }
                        val id = withContext(Dispatchers.IO) { Cook.commit(c.store, plan, "Cooked ${r.recipe.title}") }
                        val made = Cook.madeText(plan)
                        cookNotes = plan.notes
                        UndoBus.offer("${r.recipe.title}: $made", id)
                    }
                },
            )
        }
    }
}

@Composable
private fun Section(title: String) = Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge)

@Composable
private fun CheckRow(checked: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, { onToggle() })
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { content() }
    }
}

private fun minutes(m: Int) = if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"

private fun clock(m: Int) = "${m / 60}:${(m % 60).toString().padStart(2, '0')}"

/** Which recipes saved during a prep session join it. */
internal object PrepSwaps {
    /** Saved recipes that are versions of a dish already in the session ([dishOf] lists a recipe's versions). */
    fun joining(saved: List<String>, session: List<String>, dishOf: (String) -> List<String>): List<String> =
        saved.distinct().filter { it !in session && dishOf(it).any { v -> v in session } }
}

private data class SessionData(
    val session: PrepSession,
    val household: Household,
    val units: WeightUnits,
    val avatars: Map<String, String>,
    /** Recipes in the session already portioned, by title. */
    val portioned: List<String>,
    val thaw: List<ThawStep>,
)
