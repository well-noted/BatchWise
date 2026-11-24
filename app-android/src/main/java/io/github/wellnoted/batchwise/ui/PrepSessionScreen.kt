package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.alpha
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Scale
import androidx.compose.material3.AssistChip
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import io.github.wellnoted.batchwise.data.Cook
import io.github.wellnoted.batchwise.data.Thaw
import io.github.wellnoted.batchwise.core.inventory.ThawStep
import io.github.wellnoted.batchwise.data.PlanView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.wellnoted.batchwise.core.cooking.FinishFlow
import io.github.wellnoted.batchwise.core.cooking.PrepSession
import io.github.wellnoted.batchwise.core.cooking.SessionRecipe

/** A palette so each recipe's steps are easy to pick out in the timeline. */
internal val RECIPE_COLORS = listOf(0xFFEF6F8E, 0xFF5AA9E6, 0xFF8CC63F, 0xFFF2A541, 0xFFB388EB, 0xFF4DB6AC).map { androidx.compose.ui.graphics.Color(it) }

/**
 * Cook several recipes at once: gather everything, prep ingredients together
 * (all the onions at once), then follow one timeline that starts the slow,
 * hands-free steps first. Each recipe has its own portion calculator.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrepSessionScreen(recipeIds: List<String>, from: String, to: String, onBack: () -> Unit, onOpenRecipe: (String) -> Unit, onOpenChat: () -> Unit = {}, onCook: () -> Unit = {}) {
    // Versions made during the cook ("I'm out of rice") join the session; a recipe whose meals moved to one drops out.
    var sessionIds by rememberSaveable { mutableStateOf(recipeIds) }
    val recipeIds = sessionIds
    // Bumped when the cook drags a step, so the timeline is worked out again around the new order.
    var orderTick by rememberSaveable { mutableStateOf(0) }
    var planning by rememberSaveable { mutableStateOf(false) }
    val data by rememberQuery(recipeIds, from, to, orderTick) {
        val entries = store.scopedPlanEntries(from, to)
        // Core leaves cooked meals out of the session; the phone lists those recipes as ticked off.
        val portioned = entries.filter { it.cookedOn != null }.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }
            .distinct().filter { it in recipeIds }.mapNotNull(store::recipe)
            .filter { !it.prep.onTheDay }.map { it.title } // made fresh: core's note covers it; ready to eat has nothing to portion
        val session = PrepSession.build(recipeIds, from, to, entries, store::recipe, store.household() ?: Household(), catalog, io.github.wellnoted.batchwise.data.PrepOrder.load(store, recipeIds, from))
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
    /** Recipes the assistant saved as versions of ones in this session join it. */
    fun joinSaved(saved: List<String>) {
        scope.launch {
            val joining = withContext(Dispatchers.IO) { PrepSwaps.joining(saved, sessionIds) { id -> c.store.recipeIndex().groupOf(id)?.members?.map { it.id }.orEmpty() } }
            if (joining.isNotEmpty()) sessionIds = sessionIds + joining
        }
    }
    val done = remember { mutableStateListOf<String>() }
    var portioning by rememberSaveable { mutableStateOf<String?>(null) }
    /** Speaking to the assistant: "" for the whole session, else the recipe card the mic was on. */
    var speaking by rememberSaveable { mutableStateOf<String?>(null) }

    var celebrating by rememberSaveable { mutableStateOf<String?>(null) }
    var eating by rememberSaveable { mutableStateOf<String?>(null) }

    // Back from Cooking Mode with the batch finished: a cheer, then the Portion dialog (the existing record-cooking flow); one portion asks to eat it now.
    val finished by CookingFinish.recipeId.collectAsState()
    LaunchedEffect(finished, data) {
        val id = finished
        if (id == null || id !in recipeIds || data == null) return@LaunchedEffect
        CookingFinish.recipeId.value = null
        val r = data?.session?.recipes?.firstOrNull { it.recipe.id == id }
        if (r != null && Cook.finishFlow(r.recipe, r.entries) == FinishFlow.EAT_OR_SAVE) eating = id else celebrating = id
    }

    ScreenScaffold("Prep session", onBack, floating = {
        data?.let { d ->
            SpeakButton(
                { prepOnScreen(d.session, from, to, null) }, { speaking = "" },
                savedAction = { id, title -> "Open $title" to { onOpenRecipe(id) } },
                onTurnDone = { saved -> joinSaved(saved) },
            )
        }
    }) { pad ->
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
                if (s.schedule.tasks.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Button(onClick = onCook, Modifier.weight(1f)) { Text("Start cooking") }
                    if (planning) androidx.compose.material3.FilledTonalButton(onClick = { planning = false }, Modifier.weight(1f)) { Text("Done planning") }
                    else androidx.compose.material3.OutlinedButton(onClick = { planning = true }, Modifier.weight(1f)) { Text("Plan the order") }
                }
                s.notes.filter { !it.contains("already cooked") }.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                cookNotes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            }

            // Recipes, each with its own portion calculator.
            item { Section("Recipes") }
            items(portionedTitles, key = { "done/$it" }) { title ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                    Text("$title · portioned, containers are in the Kitchen", style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(s.recipes, key = { "r/" + it.recipe.id }) { r ->
                Card(colors = CardDefaults.cardColors(containerColor = tinted(color.getValue(r.recipe.id), MaterialTheme.colorScheme.surfaceContainerHigh))) {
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

            // Overnight steps that come before a recipe's cooking (marinating): the day before.
            if (s.schedule.dayBefore.isNotEmpty()) {
                item {
                    Section("The day before")
                    Text("These take overnight, so they're not on the timeline. Do them the evening before you cook.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(s.schedule.dayBefore, key = { "b/${it.recipeId}/${it.stepIndex}" }) { t ->
                    val key = "b/${t.recipeId}/${t.stepIndex}"
                    TaskCard(t, key in done, color.getValue(t.recipeId), { tick(key) }, lead = "Day before")
                }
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
                    val key = "p/" + g.name
                    StepCard(key in done, { tick(key) }) {
                        Text(g.name, style = MaterialTheme.typography.titleMedium, textDecoration = if (key in done) TextDecoration.LineThrough else null)
                        g.uses.forEach { u ->
                            Text("${u.prep}${amount(u.quantity)?.let { " · $it" } ?: ""} — ${u.recipeTitle}",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            if (planning) item(key = "planner") {
                val shown = s.schedule.tasks
                val keys = shown.map { io.github.wellnoted.batchwise.core.cooking.PlanOrder.key(it.task) }
                fun moveStep(i: Int, j: Int) {
                    scope.launch {
                        withContext(Dispatchers.IO) { io.github.wellnoted.batchwise.data.PrepOrder.move(c.store, recipeIds, from, keys, i, j) }
                        orderTick++
                    }
                }
                Text(
                    "Press and hold a step, then drag it to where you want it, or use the arrows. A recipe's own steps stay in order, and timers keep running while you do other things.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.material3.TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { io.github.wellnoted.batchwise.data.PrepOrder.clear(c.store, recipeIds, from) }; orderTick++ } }) { Text("Suggested order") }
                DragReorderList(shown, 92.dp, onMove = { i, j -> moveStep(i, j) }) { st, dragging ->
                    val i = shown.indexOf(st)
                    Card(
                        Modifier.fillMaxSize().padding(vertical = 4.dp),
                        colors = CardDefaults.cardColors(containerColor = tinted(color.getValue(st.task.recipeId), MaterialTheme.colorScheme.surfaceContainerHigh)),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (dragging) 8.dp else 0.dp),
                    ) {
                        Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.DragHandle, "Press and hold to drag", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Column(Modifier.weight(1f)) {
                                Text("${clock(st.start)} · ${st.task.recipeTitle} · ${minutes(st.end - st.start)}" + if (st.task.annotation.passive) " · hands-free" else "",
                                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text(st.task.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                            Column {
                                androidx.compose.material3.IconButton(onClick = { moveStep(i, i - 1) }, enabled = i > 0, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.KeyboardArrowUp, "Move earlier") }
                                androidx.compose.material3.IconButton(onClick = { moveStep(i, i + 1) }, enabled = i < shown.lastIndex, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.KeyboardArrowDown, "Move later") }
                            }
                        }
                    }
                }
            } else items(s.schedule.tasks, key = { "t/${it.task.recipeId}/${it.task.stepIndex}" }) { st ->
                val key = "t/${st.task.recipeId}/${st.task.stepIndex}"
                TaskCard(st.task, key in done, color.getValue(st.task.recipeId), { tick(key) }, lead = clock(st.start), length = st.end - st.start, note = st.note)
            }

            // Overnight steps once a recipe's cooking has begun (chilling until set): they carry on after the session.
            if (s.schedule.overnightAfter.isNotEmpty()) {
                item {
                    Section("Leave overnight")
                    Text("Once the timeline's done, these carry on by themselves overnight.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(s.schedule.overnightAfter, key = { "n/${it.recipeId}/${it.stepIndex}" }) { t ->
                    val key = "n/${t.recipeId}/${t.stepIndex}"
                    TaskCard(t, key in done, color.getValue(t.recipeId), { tick(key) }, lead = "Overnight")
                }
            }
            item {
                HorizontalDivider()
                if (s.schedule.atServing.isNotEmpty()) Text(
                    "Reheating and serving steps aren't part of the session: do them when you eat, from the recipe.",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Portion each recipe when it's done: weigh the cooked batch and the calculator splits it by person. Portioned marks the meals cooked and puts the containers in the Kitchen.",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    s.recipes.forEach { r -> AssistChip({ portioning = r.recipe.id }, label = { Text("Portion ${r.recipe.title}", maxLines = 1) }, leadingIcon = { Icon(Icons.Outlined.Scale, null) }) }
                }
            }
        }

        speaking?.let { focus ->
            VoiceSheet(
                prepOnScreen(data!!.session, from, to, focus.ifEmpty { null }),
                onDismiss = { speaking = null },
                onOpenChat = { speaking = null; onOpenChat() },
                onTurnDone = { saved -> joinSaved(saved) },
                savedAction = { id, title -> "Open $title" to { speaking = null; onOpenRecipe(id) } },
            )
        }

        celebrating?.let { id -> Celebration { celebrating = null; portioning = id } }
        eating?.let { id ->
            val r = s.recipes.firstOrNull { it.recipe.id == id } ?: return@let
            fun finishSingle(eatNow: Boolean) {
                eating = null
                scope.launch {
                    val (logId, plan) = withContext(Dispatchers.IO) { Cook.cookSingle(c.store, c.catalog, r.recipe, r.entries, Dates.today().toString(), eatNow) }
                    cookNotes = plan.notes
                    UndoBus.offer("${r.recipe.title}: ${if (eatNow) "eaten" else Cook.madeText(plan)}", logId)
                }
            }
            EatNowDialog(r.recipe.title, onDismiss = { eating = null }, onEat = { finishSingle(true) }, onSave = { finishSingle(false) })
        }
        portioning?.let { id ->
            val r: SessionRecipe = s.recipes.firstOrNull { it.recipe.id == id } ?: return@let
            PortionCalculatorDialog(
                r.shares, { pid -> household.person(pid)?.name ?: pid }, { pid -> avatars[pid] ?: PlanView.defaultAvatar(household, pid) },
                if (r.sharesByTarget) "${r.recipe.title}: split by each person's calorie target, since it has no nutrition to portion by."
                else "${r.recipe.title}: split by each person's portion calories.",
                units, onDismiss = { portioning = null },
                save = PortionSave("Portioned") { grams, eatingNow, whole ->
                    portioning = null
                    scope.launch {
                        val today = Dates.today().toString()
                        val plan = withContext(Dispatchers.IO) {
                            Cook.withEatingNow(Cook.plan(c.store, c.catalog, r.entries.map { it.id }, today, grams?.let { mapOf(r.recipe.id to it) }.orEmpty(), if (whole) setOf(r.recipe.id) else emptySet()), eatingNow, r.entries, today)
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
    // A round tick, as on the shopping list.
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = { onToggle() }).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            if (checked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null,
            tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
        androidx.compose.foundation.layout.Box(Modifier.weight(1f).alpha(if (checked) 0.6f else 1f)) { content() }
    }
}

/**
 * A step to follow while cooking, as a card like the Day screen's meals:
 * when it happens, the recipe it's for, the step in large type, and a tick.
 * Tapping anywhere on it marks it done (or not); a done step fades and is
 * crossed out.
 */
@Composable
private fun TaskCard(task: io.github.wellnoted.batchwise.core.cooking.CookTask, done: Boolean, recipeColor: androidx.compose.ui.graphics.Color, onToggle: () -> Unit, lead: String, length: Int? = null, note: String? = null) {
    StepCard(done, onToggle, recipeColor) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(lead, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            androidx.compose.foundation.layout.Box(Modifier.size(10.dp).background(recipeColor, androidx.compose.foundation.shape.CircleShape))
            Text(task.recipeTitle, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        StepText(task.text, task.recipeTitle, style = MaterialTheme.typography.bodyLarge, decoration = if (done) TextDecoration.LineThrough else null)
        val how = listOfNotNull(
            length?.let { minutes(it) },
            if (task.annotation.passive) "hands-free" else null,
            if (task.miseEnPlace) "get ready" else null,
        )
        if (how.isNotEmpty()) Text(how.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Medium) }
    }
}

/** [surface] with a wash of [recipe]'s colour, so a whole card says which recipe it belongs to. */
@Composable
internal fun tinted(recipe: androidx.compose.ui.graphics.Color, surface: androidx.compose.ui.graphics.Color): androidx.compose.ui.graphics.Color =
    androidx.compose.ui.graphics.lerp(surface, recipe, 0.28f)

/** The card behind every step: the tick on the right, the whole card tappable. */
@Composable
private fun StepCard(done: Boolean, onToggle: () -> Unit, tint: androidx.compose.ui.graphics.Color? = null, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth().alpha(if (done) 0.6f else 1f)
            .toggleable(value = done, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = { onToggle() }),
        colors = if (tint == null) CardDefaults.cardColors() else CardDefaults.cardColors(containerColor = tinted(tint, MaterialTheme.colorScheme.surfaceContainerHigh)),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
            Icon(
                if (done) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, if (done) "Done" else "Not done yet",
                Modifier.size(28.dp), tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            )
        }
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

private fun prepOnScreen(s: PrepSession, from: String, to: String, focus: String?) =
    io.github.wellnoted.batchwise.agent.OnScreen.PrepSession(
        from, to,
        s.recipes.map { r ->
            io.github.wellnoted.batchwise.agent.OnScreen.SessionRecipe(
                r.recipe.id, r.recipe.title,
                r.entries.map { e -> io.github.wellnoted.batchwise.agent.OnScreen.SessionMeal(e.id, e.date, e.occasionId, e.attendees.map { it.personId }) },
            )
        },
        focus,
    )
