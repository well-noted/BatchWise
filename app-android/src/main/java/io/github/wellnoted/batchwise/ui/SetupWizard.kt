package io.github.wellnoted.batchwise.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Kitchen
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.AppContainer
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.data.FirstRun
import io.github.wellnoted.batchwise.data.FirstRunStatus
import io.github.wellnoted.batchwise.data.PlanView
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.ThisPhone
import io.github.wellnoted.batchwise.data.WizardFlow
import io.github.wellnoted.batchwise.data.WizardStep
import io.github.wellnoted.batchwise.ui.theme.Card
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The first-time setup: a few short screens for the server, who's eating, units and
 * calories, and the day, then a tour of the modes. Each step has its own Skip and
 * "Skip setup" in the corner leaves at once; nothing here is needed to use the app, and
 * everything it sets is also in Settings. [rerun] is "Run setup again" from Settings:
 * it leaves what setup recorded alone and goes back to Settings at the end.
 */
@Composable
fun SetupWizard(rerun: Boolean, onExit: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var stepIndex by rememberSaveable { mutableStateOf(0) }
    var skippedIndexes by rememberSaveable { mutableStateOf(listOf<Int>()) }
    val flow = WizardFlow(WizardStep.entries[stepIndex], skippedIndexes.map { WizardStep.entries[it] }.toSet())
    fun go(f: WizardFlow) { stepIndex = f.step.ordinal; skippedIndexes = f.skipped.map { it.ordinal } }

    fun leave(status: FirstRunStatus) {
        scope.launch {
            if (!rerun) withContext(Dispatchers.IO) {
                ensureSomeone(c)
                FirstRun.record(c.store, status)
            }
            onExit()
        }
    }

    BackHandler(enabled = !flow.isFirst) { go(flow.back()) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (flow.isLast) "" else "Step ${flow.position} of ${flow.count}",
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!flow.isLast) TextButton(onClick = { leave(FirstRunStatus.DISMISSED) }) { Text(if (rerun) "Exit setup" else "Skip setup") }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val next = { go(flow.next()) }
            when (flow.step) {
                WizardStep.WELCOME -> WelcomeStep()
                WizardStep.SERVER -> ServerStep(next)
                WizardStep.PEOPLE -> PeopleStep()
                WizardStep.CALORIES -> CaloriesStep(next)
                WizardStep.DAY -> DayStep(next)
                WizardStep.KITCHEN -> {
                    Heading("Your kitchen", "Say what you cook with, so prep sessions are timed around it. A double oven, an Instant Pot or two large burners all change the plan. You can change this any time.")
                    KitchenEquipmentSetting()
                }
                WizardStep.TOUR -> TourStep()
                WizardStep.DONE -> DoneStep(flow, rerun)
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // The steps with a form of their own have its save button as the one primary action.
            val ownSave = flow.step == WizardStep.CALORIES || flow.step == WizardStep.DAY
            when {
                flow.isLast -> Button(onClick = { leave(FirstRunStatus.FINISHED) }, Modifier.fillMaxWidth()) { Text(if (rerun) "Back to Settings" else "Start using BatchWise") }
                ownSave -> {}
                else -> Button(onClick = { go(flow.next()) }, Modifier.fillMaxWidth()) { Text(if (flow.isFirst) "Get started" else "Continue") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (!flow.isFirst) TextButton(onClick = { go(flow.back()) }) { Text("Back") } else Text("")
                if (flow.step.skippable) TextButton(onClick = { go(flow.skip()) }) { Text(skipLabel(flow.step)) }
            }
        }
    }
}

private fun skipLabel(step: WizardStep) = when (step) {
    WizardStep.SERVER -> "Use without a server"
    WizardStep.TOUR -> "Skip the tour"
    else -> "Skip"
}

/**
 * Setup can end with no one added, but the app needs a person, so a placeholder "Me" is
 * added (rename it in Settings). Not while a server is set up: it brings the household.
 */
private fun ensureSomeone(c: AppContainer) {
    if (c.store.household()?.people?.isNotEmpty() == true || c.syncConfigured()) return
    c.store.commit("Set up household", listOf(Change.UpsertPerson(Person("me", "Me", PersonKind.MEMBER, kcalOverride = 2000.0))))
    ThisPhone.set(c.store, "me")
}

@Composable
private fun Heading(title: String, body: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
    Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun WelcomeStep() {
    Heading(
        "Welcome to BatchWise",
        "Plan meals for your household, cook in batches, and keep track of what's at home. Portions are sized to each person's own calories.",
    )
    Text(
        "A few quick questions set it up: your server if you have one, who's eating, units and calories, and your day. " +
            "Every one can be skipped, and all of it stays in Settings.",
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun ServerStep(onConnected: () -> Unit) {
    val info by rememberQuery { store.meta(SyncClient.META_URL).orEmpty() to syncConfigured() }
    Heading(
        "Your household",
        "Connect to your household's BatchWise server to share plans, recipes and lists across phones and let AI assistants help plan. It is optional. " +
            "Without one, BatchWise works fully on this phone.",
    )
    val (url, connected) = info ?: return Loading(Modifier.fillMaxWidth().padding(32.dp))
    if (connected) Text("Connected to $url.", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    ServerConnectForm(url, connected, onConnected = onConnected)
}

private data class PeopleInfo(val people: List<Person>, val avatars: Map<String, String>, val me: String?, val household: Household?)

@Composable
private fun rememberPeople() = rememberQuery {
    val h = store.household()
    PeopleInfo(h?.members().orEmpty(), store.avatars(), ThisPhone.personId(store, h), h)
}

@Composable
private fun PeopleStep() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val loaded by rememberPeople()
    var adding by rememberSaveable { mutableStateOf(false) }
    Heading("Who's eating?", "Everyone gets portions sized to their own calories. Add the people you cook for; you can add more later.")
    val info = loaded ?: return Loading(Modifier.fillMaxWidth().padding(32.dp))
    info.people.forEach { p ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val avatar = info.avatars[p.id] ?: info.household?.let { PlanView.defaultAvatar(it, p.id) } ?: PlanView.AVATAR_CHOICES.first()
            Avatar(avatar, 40)
            Text(p.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (info.people.size > 1) FilterChip(
                info.me == p.id, { scope.launch(Dispatchers.IO) { ThisPhone.set(c.store, p.id) } },
                label = { Text(if (info.me == p.id) "This phone" else "Mine") },
            )
        }
    }
    if (info.people.size > 1) {
        Text("Tap Mine on the person this phone is for: their day opens first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (info.people.isEmpty() || adding) {
        Card(Modifier.fillMaxWidth()) {
            PersonEditor(null, setOf(PersonSection.WHO), saveLabel = "Add") { id ->
                scope.launch(Dispatchers.IO) { if (info.me == null) ThisPhone.set(c.store, id) }
                adding = false
            }
        }
    } else {
        OutlinedButton(onClick = { adding = true }, Modifier.fillMaxWidth()) { Text("Add someone else") }
    }
}

/** Who the calories and day steps are about: this phone's person, or a pick when there are several. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhoseChoice(info: PeopleInfo, content: @Composable (String) -> Unit) {
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val who = picked?.takeIf { id -> info.people.any { it.id == id } } ?: info.me ?: info.people.first().id
    if (info.people.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        info.people.forEach { p -> FilterChip(who == p.id, { picked = p.id }, label = { Text(p.name) }) }
    }
    key(who) { content(who) }
}

@Composable
private fun NobodyYet() {
    Text("Add who's eating on the previous step first, or do this later in Settings → Household.", style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun CaloriesStep(next: () -> Unit) {
    val loaded by rememberPeople()
    Heading("Units and calories", "Pick how amounts are shown, then set a daily calorie goal. Not sure of the number? Work it out from height, weight and activity.")
    Card(Modifier.fillMaxWidth()) { MeasurementsSetting() }
    val info = loaded ?: return Loading(Modifier.fillMaxWidth().padding(32.dp))
    if (info.people.isEmpty()) return NobodyYet()
    WhoseChoice(info) { who -> PersonEditor(who, setOf(PersonSection.CALORIES), saveLabel = "Save and continue") { next() } }
}

@Composable
private fun DayStep(next: () -> Unit) {
    val loaded by rememberPeople()
    var food by rememberSaveable { mutableStateOf(false) }
    Heading("Your day", "How many meals do you eat in a day? Calories are shared across them.")
    val info = loaded ?: return Loading(Modifier.fillMaxWidth().padding(32.dp))
    if (info.people.isEmpty()) return NobodyYet()
    TextButton(onClick = { food = !food }) { Text(if (food) "Hide allergies and diets" else "Allergies and diets…") }
    WhoseChoice(info) { who ->
        PersonEditor(who, if (food) setOf(PersonSection.DAY, PersonSection.FOOD) else setOf(PersonSection.DAY), saveLabel = "Save and continue") { next() }
    }
}

@Composable
private fun TourStep() {
    Heading("What BatchWise does", "Everything here is optional; each part is a tab or a button in the app.")
    TourRow(Icons.Filled.WbSunny, Tint.Amber, "Day", "Today's meals for each person, sized to their calories. A meal counts as eaten only when you say so.")
    TourRow(Icons.Filled.CalendarMonth, Tint.Blue, "Week", "Plan the days from your recipes and cook several meals in one batch.")
    TourRow(Icons.Filled.Timer, Tint.Pink, "Cook with timers", "Cooking Mode walks through the steps and runs kitchen timers. Amounts live in the ingredient list, scaled to each person.")
    TourRow(Icons.Filled.Kitchen, Tint.Teal, "Kitchen", "What you have at home, in whole packs and levels like opened or low. It changes only when you tell it.")
    TourRow(Icons.Filled.ShoppingCart, Tint.Green, "Shopping", "A list built from the plan and what you already have.")
    TourRow(Icons.Filled.Restaurant, Tint.Orange, "Recipes", "Import your own recipes from a web page or a file.")
    TourRow(Icons.Filled.AutoAwesome, Tint.Purple, "Assistant", "Ask in chat to plan, log a meal or find a recipe. Choose one under Settings → Assistants.")
}

@Composable
private fun TourRow(icon: ImageVector, tint: Color, title: String, text: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        RowIcon(icon, tint)
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DoneStep(flow: WizardFlow, rerun: Boolean) {
    Heading("You're all set", if (rerun) "Anything you changed is already saved." else "BatchWise is ready to use.")
    val left = flow.leftForLater()
    if (left.isNotEmpty()) {
        Text("Still to do, whenever you like", style = MaterialTheme.typography.titleMedium)
        left.forEach { s ->
            Column {
                Text(s.title, style = MaterialTheme.typography.bodyLarge)
                Text(s.whereLater, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Text("To go through this again, open Settings and tap Run setup again.", style = MaterialTheme.typography.bodyMedium)
}
