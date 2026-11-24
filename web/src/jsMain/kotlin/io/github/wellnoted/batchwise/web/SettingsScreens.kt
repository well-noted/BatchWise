package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.StoreCategoryDef
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.macros.MacroSplit
import io.github.wellnoted.batchwise.core.people.ActivityLevel
import io.github.wellnoted.batchwise.core.people.CalorieWorkout
import io.github.wellnoted.batchwise.core.people.Imperial
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.people.Sex
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import kotlinx.browser.window
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Ul
import kotlin.math.roundToInt

private val ALLERGENS = DietRule.PRESETS.filter { it.id.startsWith("allergen_") }
private val DIETS = DietRule.PRESETS.filterNot { it.id.startsWith("allergen_") }

private fun describe(p: MacroProfile): String {
    val s = p.split
    return if (s is MacroSplit.Percent) "${p.name} (P${s.protein.roundToInt()} / C${s.carbs.roundToInt()} / F${s.fat.roundToInt()})" else p.name
}

@Composable
fun SettingsScreen(model: SettingsModel, products: ProductsModel, router: Router, me: WebMe) {
    val tab = SettingsTab.of(router.sub)
    LaunchedEffect(Unit) { model.load() }
    Div(attrs = { classes("page-head") }) { H1(attrs = { classes("grow") }) { Text("Settings") } }
    Div(attrs = { classes("row", "tabs") }) {
        SettingsTab.entries.forEach { t ->
            Button(attrs = { classes("chip"); if (tab == t) classes("on"); onClick { router.go(Place.Settings, t.path) } }) { Text(t.label) }
        }
    }
    LaunchedEffect(model.note) { if (model.note != null) { kotlinx.coroutines.delay(3000); model.note = null } }
    model.note?.let { Div(attrs = { classes("banner") }) { Text(it) } }
    model.error?.let { msg ->
        Div(attrs = { classes("banner", "error", "row") }) {
            Span(attrs = { classes("grow") }) { Text(msg) }
            Button(attrs = { classes("btn", "text"); onClick { model.error = null } }) { Text("Dismiss") }
        }
    }
    val h = model.household
    if (h == null) {
        P(attrs = { classes("muted") }) { Text("Loading…") }
        return
    }
    when (tab) {
        SettingsTab.PEOPLE -> PeopleTab(model, h, me)
        SettingsTab.HOUSEHOLD -> HouseholdTab(model, h, me)
        SettingsTab.STORES -> StoresTab(model, h)
        SettingsTab.PRODUCTS -> ProductsTab(products, h)
        SettingsTab.DEVICES -> DevicesTab(model, h, me)
    }
}

// ---- People ----

@Composable
private fun PeopleTab(model: SettingsModel, h: Household, me: WebMe) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<PersonDraft?>(null) }
    var removing by remember { mutableStateOf<Person?>(null) }
    var travelling by remember { mutableStateOf<String?>(null) }
    // The person whose Travel dialog gave way to the guest form, so it comes back when the form closes.
    var backToTravel by remember { mutableStateOf<String?>(null) }
    val groups = listOf(PersonKind.MEMBER to "Household", PersonKind.FRIEND to "Friends", PersonKind.GUEST to "Guests")
    Div(attrs = { classes("row") }) {
        P(attrs = { classes("grow", "muted", "small") }) { Text("Each person's calories, food and plan type. Portions are worked out from these.") }
        Button(attrs = { classes("btn", "tonal"); onClick { editing = PersonDraft(null) } }) { Icon("i-person"); Text("Add a person") }
    }
    groups.forEach { (kind, label) ->
        val people = h.people.filter { it.kind == kind }
        if (people.isEmpty()) return@forEach
        H3 { Text(label) }
        Ul(attrs = { classes("list") }) {
            people.forEach { p ->
                Li {
                    Span(attrs = { classes("avatar"); attr("aria-hidden", "true") }) { Text(io.github.wellnoted.batchwise.core.people.Avatars.of(h, p.id)) }
                    Div(attrs = { classes("grow") }) {
                        P {
                            Text(p.name)
                            if (p.id == me.personId) Span(attrs = { classes("chip", "on") }) { Text("You") }
                        }
                        P(attrs = { classes("muted", "small") }) {
                            Text(buildList {
                                add("${p.dailyKcal().roundToInt()} kcal")
                                add(p.macroProfile.name)
                                if (p.restrictions.isNotEmpty()) add(p.restrictions.joinToString { it.rule.name })
                                if (p.balancing.enabled) add("balancing on")
                                if (p.child) add("child")
                                if (p.tripId != null) add(if (p.kind == PersonKind.MEMBER) "travelling" else "on a trip")
                            }.joinToString(" · "))
                        }
                    }
                    if (p.kind == PersonKind.MEMBER) Button(attrs = { classes("btn", "text"); onClick { travelling = p.id } }) { Text(if (p.tripId != null) "Trip" else "Travel") }
                    Button(attrs = { classes("btn", "text"); onClick { editing = PersonDraft.of(p, h) } }) { Text("Edit") }
                    Button(attrs = { classes("btn", "text"); onClick { removing = p } }) { Text("Remove") }
                }
            }
        }
    }
    editing?.let { d -> PersonDialog(model, h, d, onClose = { editing = null; backToTravel?.let { travelling = it; backToTravel = null } }) }
    travelling?.let { id -> if (h.person(id) != null) TripDialog(model, h, id, onClose = { travelling = null }, onAddGuest = { trip -> backToTravel = travelling; travelling = null; editing = PersonDraft(null, kind = PersonKind.FRIEND, tripId = trip) }) }
    removing?.let { p ->
        Dialog("Remove ${p.name}?", { removing = null }) {
            P { Text("${p.name} comes off the household. Meals already planned keep their records, and History can undo it.") }
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("btn"); if (model.busy) disabled(); onClick { scope.launch { if (model.removePerson(p)) removing = null } } }) { Text("Remove") }
                Button(attrs = { classes("btn", "text"); onClick { removing = null } }) { Text("Cancel") }
            }
        }
    }
}

/**
 * One member's travel mode. Switching it on takes only them out of the household's plan, shopping and cooking
 * (nobody else changes). Members who are also travelling can be joined to share one party, and the party's
 * guests are added here: a generic "Guest A" at 2000 kcal, or someone by name (the person form, sized from
 * their body, with their allergies and diets), or a friend already saved.
 */
@Composable
private fun TripDialog(model: SettingsModel, h: Household, personId: String, onClose: () -> Unit, onAddGuest: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val p = h.person(personId) ?: return
    val tripId = p.tripId
    val trip = tripId?.let { Trips.trip(h, it) }
    Dialog("Travel mode: ${p.name}", onClose) {
        P(attrs = { classes("small", "muted") }) {
            Text("With travel mode on, ${p.name} plans, shops and cooks apart from the household, on their own or with the people they travel with. Nobody else in the household changes.")
        }
        Div(attrs = { classes("row") }) {
            Button(attrs = { classes("chip"); if (tripId == null) classes("on"); if (model.busy) disabled(); onClick { scope.launch { model.setTravel(p, false) } } }) { Text("At home") }
            Button(attrs = { classes("chip"); if (tripId != null) classes("on"); if (model.busy) disabled(); onClick { scope.launch { model.setTravel(p, true) } } }) { Text("Travelling") }
        }
        if (trip != null && trip.travelers.singleOrNull()?.id == p.id && trip.guests.isNotEmpty()) {
            P(attrs = { classes("small", "muted") }) {
                Text("Coming home ends the trip: generic guests are removed and named guests stay in Friends. History can undo it.")
            }
        }
        if (trip != null) {
            H3 { Text("Travelling with") }
            val companions = Trips.companions(h, p.id)
            val joinable = Trips.joinable(h, p.id)
            if (companions.isEmpty() && joinable.isEmpty()) {
                P(attrs = { classes("small", "muted") }) { Text("Nobody else has travel mode on. When they do, you can say you're travelling together.") }
            } else {
                Div(attrs = { classes("row") }) {
                    companions.forEach { c ->
                        Button(attrs = {
                            classes("chip", "on"); if (model.busy) disabled()
                            attr("title", "Travel on your own again"); onClick { scope.launch { model.travelApart(p) } }
                        }) { Text(c.name) }
                    }
                    joinable.forEach { o ->
                        Button(attrs = { classes("chip"); if (model.busy) disabled(); onClick { scope.launch { model.travelWith(p, o) } } }) { Text(o.name) }
                    }
                }
                P(attrs = { classes("small", "muted") }) { Text("Tap someone to travel together; tap again to travel apart.") }
            }

            H3 { Text("Guests") }
            if (trip.guests.isEmpty()) P(attrs = { classes("small", "muted") }) { Text("Add the people you're planning for besides your party.") }
            Ul(attrs = { classes("list") }) {
                trip.guests.forEach { g ->
                    Li {
                        Div(attrs = { classes("grow") }) {
                            P { Text(g.name) }
                            P(attrs = { classes("muted", "small") }) {
                                Text(buildList {
                                    add("${g.dailyKcal().roundToInt()} kcal" + if (g.kind == PersonKind.GUEST) " (standard)" else "")
                                    if (g.restrictions.isNotEmpty()) add(g.restrictions.joinToString { it.rule.name })
                                }.joinToString(" · "))
                            }
                        }
                        Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); onClick { scope.launch { model.removeGuest(g) } } }) { Text("Remove") }
                    }
                }
            }
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("btn", "tonal"); if (model.busy) disabled(); onClick { scope.launch { tripId?.let { model.addGenericGuest(it) } } } }) {
                    Text("Add ${Trips.genericGuest(h, tripId!!).name}")
                }
                Button(attrs = { classes("btn", "outlined"); onClick { tripId?.let(onAddGuest) } }) { Text("Add someone by name") }
            }
            val saved = h.people.filter { it.kind == PersonKind.FRIEND && it.tripId == null }
            if (saved.isNotEmpty()) {
                P(attrs = { classes("small", "muted") }) { Text("Or bring someone you've travelled with before:") }
                Div(attrs = { classes("row") }) {
                    saved.forEach { f ->
                        Button(attrs = { classes("chip"); if (model.busy) disabled(); onClick { scope.launch { tripId?.let { model.addSavedGuest(it, f) } } } }) { Text(f.name) }
                    }
                }
            }
        }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
        Div(attrs = { classes("row") }) { Button(attrs = { classes("btn"); onClick { onClose() } }) { Text("Done") } }
    }
}

@Composable
private fun PersonDialog(model: SettingsModel, h: Household, start: PersonDraft, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf(start) }
    var workingOut by remember { mutableStateOf(false) }
    val guestOnTrip = start.id == null && start.tripId != null
    Dialog(if (guestOnTrip) "Add a guest to the trip" else if (start.id == null) "Add a person" else "Edit ${start.name}", onClose) {
        val shown = d.shownAvatar(h)
        Div(attrs = { classes("row"); attr("role", "group"); attr("aria-label", "Avatar") }) {
            io.github.wellnoted.batchwise.core.people.Avatars.CHOICES.forEach { e ->
                Button(attrs = {
                    classes("chip", "avatar-choice"); if (e == shown) classes("on")
                    attr("aria-pressed", (e == shown).toString())
                    onClick { d = d.copy(avatar = e) }
                }) { Text(e) }
            }
        }
        Div(attrs = { classes("field") }) {
            Label(forId = "p-name") { Text("Name") }
            Input(InputType.Text, attrs = { id("p-name"); value(d.name); onInput { d = d.copy(name = it.value) } })
        }
        if (guestOnTrip) P(attrs = { classes("small", "muted") }) {
            Text("They're saved as a friend, so a later trip can bring them along. Their calories come from their height, weight and sex: use Work out calories.")
        }
        Div(attrs = { classes("row") }) {
            if (!guestOnTrip) listOf(PersonKind.MEMBER to "Household member", PersonKind.FRIEND to "Friend", PersonKind.GUEST to "Guest").forEach { (k, label) ->
                Button(attrs = { classes("chip"); if (d.kind == k) classes("on"); onClick { d = d.copy(kind = k) } }) { Text(label) }
            }
            Button(attrs = { classes("chip"); if (d.child) classes("on"); onClick { d = d.copy(child = !d.child) }; attr("title", "Never offered alcohol") }) { Text("Child") }
        }

        H3 { Text("Calories") }
        Div(attrs = { classes("row") }) {
            Div(attrs = { classes("field") }) {
                Label(forId = "p-kcal") { Text("Daily kcal") }
                Input(InputType.Number, attrs = { id("p-kcal"); value(d.kcal); onInput { d = d.copy(kcal = it.value?.toString() ?: "") } })
            }
            Button(attrs = { classes("btn", "outlined"); onClick { workingOut = true } }) { Text(if (d.body == null) "Work out calories" else "Work them out again") }
        }
        d.body?.let { b ->
            val suggested = CalorieWorkout.workOut(b.sex, b.heightCm, b.weightKg, b.ageYears, b.activity, d.goal)?.second
            if (suggested != null) P(attrs = { classes("small", "muted") }) { Text("Worked out from their details: $suggested kcal. The number above is what portions use.") }
        }
        Div(attrs = { classes("field") }) {
            Label(forId = "p-profile") { Text("Macro profile") }
            Select(attrs = { id("p-profile"); onChange { v -> d = d.copy(profileId = v.value ?: d.profileId) } }) {
                MacroProfile.PRESETS.forEach { p -> Option(p.id, attrs = { if (p.id == d.profileId) attr("selected", "") }) { Text(describe(p)) } }
            }
        }

        if (d.kind == PersonKind.MEMBER) {
            H3 { Text("Plan type") }
            Div(attrs = { classes("row") }) {
                h.dayTemplates.filter { it.occasions.isNotEmpty() && it.kcalMultiplier == 1.0 }.forEach { t ->
                    Button(attrs = { classes("chip"); if (d.templateId == t.id) classes("on"); onClick { d = d.copy(templateId = t.id) } }) { Text(t.name) }
                }
            }
            h.dayTemplates.firstOrNull { it.id == d.templateId }?.let { t ->
                val total = t.occasions.sumOf { it.kcalShare }
                P(attrs = { classes("small", "muted") }) { Text(t.occasions.joinToString(" · ") { "${it.label} ${(it.kcalShare / total * 100).roundToInt()}%" }) }
            }
        }

        H3 { Text("Allergies") }
        Div(attrs = { classes("row") }) {
            ALLERGENS.forEach { r -> Button(attrs = { classes("chip"); if (d.has(r)) classes("on"); onClick { d = d.toggle(r, Severity.ALLERGY) } }) { Text(r.name) } }
        }
        H3 { Text("Diets and dislikes") }
        Div(attrs = { classes("row") }) {
            DIETS.forEach { r -> Button(attrs = { classes("chip"); if (d.has(r)) classes("on"); onClick { d = d.toggle(r, Severity.PREFERENCE) } }) { Text(r.name) } }
        }
        P(attrs = { classes("small", "muted") }) { Text("Recipes flag ingredients that conflict. Allergen info from USDA foods is inferred, so treat flags as a prompt to check.") }

        if (d.kind == PersonKind.MEMBER) {
            H3 { Text("Calorie balancing") }
            val bal = d.balancing
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("chip"); if (bal.enabled) classes("on"); onClick { d = d.copy(balancing = bal.copy(enabled = !bal.enabled)) } }) { Text(if (bal.enabled) "On" else "Off") }
                if (bal.enabled) {
                    Label(forId = "p-spread") { Text("Spread over") }
                    Input(InputType.Number, attrs = {
                        id("p-spread"); classes("qty"); attr("min", "${BalanceSettings.MIN_SPREAD}"); attr("max", "${BalanceSettings.MAX_SPREAD}"); value(bal.spreadDays)
                        onInput { v -> v.value?.toInt()?.let { d = d.copy(balancing = bal.copy(spreadDays = it)) } }
                    })
                    Text("days, never below")
                    Input(InputType.Number, attrs = {
                        classes("qty"); attr("aria-label", "Lowest percent"); attr("min", "0"); attr("max", "${BalanceSettings.MAX_LOWEST}"); value(bal.lowestPercent)
                        onInput { v -> v.value?.toInt()?.let { d = d.copy(balancing = bal.copy(lowestPercent = it)) } }
                    })
                    Text("% of the target")
                }
            }
            P(attrs = { classes("small", "muted") }) { Text("A day over or under target is evened out over the coming days by making only their portions smaller or bigger, never the recipes.") }

            H3 { Text("Water") }
            val w = d.water
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("chip"); if (w.enabled) classes("on"); onClick { d = d.copy(water = w.copy(enabled = !w.enabled)) } }) { Text(if (w.enabled) "Shown on Day" else "Hidden") }
                Label(forId = "p-goal") { Text("Goal ml") }
                Input(InputType.Number, attrs = {
                    id("p-goal"); classes("qty"); attr("placeholder", "auto"); value(w.goalMl?.roundToInt()?.toString() ?: "")
                    onInput { v -> d = d.copy(water = w.copy(goalMl = v.value?.toDouble())) }
                })
                Label(forId = "p-glass") { Text("Glass") }
                Input(InputType.Number, attrs = { id("p-glass"); classes("qty"); value(w.glassMl.roundToInt()); onInput { v -> v.value?.toDouble()?.let { d = d.copy(water = w.copy(glassMl = it)) } } })
                Label(forId = "p-bottle") { Text("Bottle") }
                Input(InputType.Number, attrs = { id("p-bottle"); classes("qty"); value(w.bottleMl.roundToInt()); onInput { v -> v.value?.toDouble()?.let { d = d.copy(water = w.copy(bottleMl = it)) } } })
            }
        }

        Div(attrs = { classes("row") }) {
            Button(attrs = { classes("btn"); if (!d.valid || model.busy) disabled(); onClick { scope.launch { if (model.savePerson(d)) onClose() } } }) { Text("Save") }
            Button(attrs = { classes("btn", "text"); onClick { onClose() } }) { Text("Cancel") }
        }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
    if (workingOut) WorkOutDialog(d, onUse = { body, goal, kcal -> d = d.copy(body = body, goal = goal, kcal = kcal.toString()); workingOut = false }, onClose = { workingOut = false })
}

/** "Work out calories", from core's [CalorieWorkout] as on the phone. US units unless the browser's language uses metric. */
@Composable
private fun WorkOutDialog(d: PersonDraft, onUse: (io.github.wellnoted.batchwise.core.people.Body, io.github.wellnoted.batchwise.core.people.Goal, Int) -> Unit, onClose: () -> Unit) {
    val imperial = window.navigator.language.endsWith("-US") || window.navigator.language == "en"
    val b = d.body
    var sex by remember { mutableStateOf(b?.sex ?: Sex.UNSPECIFIED) }
    var age by remember { mutableStateOf(b?.ageYears?.toString() ?: "") }
    var cm by remember { mutableStateOf(b?.heightCm?.roundToInt()?.toString() ?: "") }
    var feet by remember { mutableStateOf(b?.heightCm?.let { (it / 2.54 / 12).toInt().toString() } ?: "") }
    var inches by remember { mutableStateOf(b?.heightCm?.let { ((it / 2.54) % 12).roundToInt().toString() } ?: "") }
    var weight by remember { mutableStateOf(b?.weightKg?.let { if (imperial) (it / 0.45359237).roundToInt() else it.roundToInt() }?.toString() ?: "") }
    var activity by remember { mutableStateOf(b?.activity ?: ActivityLevel.LIGHT) }
    var goal by remember { mutableStateOf(CalorieWorkout.goalFor(d.goal)) }

    val heightCm = if (imperial) feet.toIntOrNull()?.let { Imperial.feetInchesToCm(it, inches.toDoubleOrNull() ?: 0.0) } else cm.toDoubleOrNull()
    val weightKg = weight.toDoubleOrNull()?.let { if (imperial) Imperial.lbToKg(it) else it }
    val worked = CalorieWorkout.workOut(sex, heightCm, weightKg, age.toIntOrNull(), activity, goal)

    Dialog("Work out ${d.name.ifBlank { "their" }.let { if (it == "their") it else "$it's" }} calories", onClose) {
        Div(attrs = { classes("row") }) {
            listOf(Sex.FEMALE to "Female", Sex.MALE to "Male", Sex.UNSPECIFIED to "Not saying").forEach { (s, label) ->
                Button(attrs = { classes("chip"); if (sex == s) classes("on"); onClick { sex = s } }) { Text(label) }
            }
        }
        Div(attrs = { classes("row") }) {
            Div(attrs = { classes("field") }) { Label(forId = "w-age") { Text("Age") }; Input(InputType.Text, attrs = { id("w-age"); classes("qty"); value(age); onInput { age = it.value.filter(Char::isDigit) } }) }
            if (imperial) {
                Div(attrs = { classes("field") }) { Label(forId = "w-ft") { Text("Height, feet") }; Input(InputType.Text, attrs = { id("w-ft"); classes("qty"); value(feet); onInput { feet = it.value.filter(Char::isDigit) } }) }
                Div(attrs = { classes("field") }) { Label(forId = "w-in") { Text("inches") }; Input(InputType.Text, attrs = { id("w-in"); classes("qty"); value(inches); onInput { inches = it.value.filter(Char::isDigit) } }) }
            } else {
                Div(attrs = { classes("field") }) { Label(forId = "w-cm") { Text("Height in cm") }; Input(InputType.Text, attrs = { id("w-cm"); classes("qty"); value(cm); onInput { cm = it.value.filter(Char::isDigit) } }) }
            }
            Div(attrs = { classes("field") }) {
                Label(forId = "w-wt") { Text(if (imperial) "Weight in pounds" else "Weight in kg") }
                Input(InputType.Text, attrs = { id("w-wt"); classes("qty"); value(weight); onInput { weight = it.value.filter { c -> c.isDigit() || c == '.' } } })
            }
        }
        H3 { Text("How active") }
        Div(attrs = { classes("stack") }) {
            CalorieWorkout.activityWords.forEach { (level, words) ->
                Button(attrs = { classes("chip"); if (activity == level) classes("on"); onClick { activity = level } }) { Text(words) }
            }
        }
        H3 { Text("Goal") }
        Div(attrs = { classes("row") }) {
            CalorieWorkout.goals.forEach { (g, label) -> Button(attrs = { classes("chip"); if (goal == g) classes("on"); onClick { goal = g } }) { Text(label) } }
        }
        P(attrs = { if (worked == null) classes("muted") }) {
            Text(worked?.let { "About ${it.second} kcal a day. You can still change the number by hand." } ?: "Fill in age, height and weight to see the number.")
        }
        Div(attrs = { classes("row") }) {
            Button(attrs = { classes("btn"); if (worked == null) disabled(); onClick { worked?.let { (body, k) -> onUse(body, goal, k) } } }) { Text(worked?.let { "Use ${it.second}" } ?: "Use it") }
            Button(attrs = { classes("btn", "text"); onClick { onClose() } }) { Text("Cancel") }
        }
    }
}

// ---- Household ----

@Composable
private fun HouseholdTab(model: SettingsModel, h: Household, me: WebMe) {
    val scope = rememberCoroutineScope()
    var zone by remember(h.timeZone) { mutableStateOf(h.timeZone ?: "") }
    var dislikes by remember(h.dislikes) { mutableStateOf(h.dislikes.joinToString(", ")) }
    val browserZone = js("Intl.DateTimeFormat().resolvedOptions().timeZone") as? String
    Div(attrs = { classes("grid") }) {
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Assistants") }
            P(attrs = { classes("small", "muted") }) {
                Text(if (h.autoApprove) "Assistants' changes apply straight away. They're still in History and can be undone." else "Assistants' changes wait in Proposals until someone approves them.")
            }
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("chip"); if (!h.autoApprove) classes("on"); onClick { scope.launch { model.setAutoApprove(false) } } }) { Text("Ask first") }
                Button(attrs = { classes("chip"); if (h.autoApprove) classes("on"); onClick { scope.launch { model.setAutoApprove(true) } } }) { Text("Approve automatically") }
            }
        }
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Beans") }
            P(attrs = { classes("small", "muted") }) { Text("Prefer cooking dried beans to buying canned: planned meals that need beans get a reminder to start them, and the list stops adding cans a batch can cover.") }
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("chip"); if (!h.homemadeBeans) classes("on"); onClick { scope.launch { model.setHomemadeBeans(false) } } }) { Text("Buy canned") }
                Button(attrs = { classes("chip"); if (h.homemadeBeans) classes("on"); onClick { scope.launch { model.setHomemadeBeans(true) } } }) { Text("Cook my own") }
            }
        }
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Your kitchen") }
            P(attrs = { classes("small", "muted") }) {
                Text("What you cook with. Prep sessions are timed around it: a double oven takes two dishes at once, no more pans run than you have large burners, and an Instant Pot cooks one batch at a time. Until you list something, one oven and four burners are assumed.")
            }
            io.github.wellnoted.batchwise.core.cooking.ApplianceType.entries.forEach { type ->
                val n = io.github.wellnoted.batchwise.core.cooking.Appliances.count(h.appliances, type)
                Div(attrs = { classes("row") }) {
                    Div(attrs = { classes("grow") }) {
                        Text(type.label)
                        if (type.hint.isNotEmpty()) P(attrs = { classes("small", "muted") }) { Text(type.hint) }
                    }
                    Button(attrs = { classes("btn", "text"); attr("aria-label", "Fewer ${type.label}"); if (model.busy || n == 0) disabled(); onClick { scope.launch { model.setAppliance(type, n - 1) } } }) { Text("−") }
                    Span { Text("$n") }
                    Button(attrs = { classes("btn", "text"); attr("aria-label", "More ${type.label}"); if (model.busy || n >= type.max) disabled(); onClick { scope.launch { model.setAppliance(type, n + 1) } } }) { Text("+") }
                }
            }
            if (io.github.wellnoted.batchwise.core.cooking.Appliances.count(h.appliances, io.github.wellnoted.batchwise.core.cooking.ApplianceType.INSTANT_POT) > 0) {
                P(attrs = { classes("small", "muted") }) { Text("Always cook beans in the Instant Pot: dried beans and lentils in recipes are timed as a hands-free pressure cook.") }
                Div(attrs = { classes("row") }) {
                    Button(attrs = { classes("chip"); if (!h.instantPotBeans) classes("on"); onClick { scope.launch { model.setInstantPotBeans(false) } } }) { Text("Recipe's way") }
                    Button(attrs = { classes("chip"); if (h.instantPotBeans) classes("on"); onClick { scope.launch { model.setInstantPotBeans(true) } } }) { Text("Instant Pot") }
                }
            }
        }
        ExportCard(h, me)
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Time zone") }
            P(attrs = { classes("small", "muted") }) { Text("Decides what \"today\" is for dates the server stamps. Empty uses the server's own.") }
            Div(attrs = { classes("row") }) {
                Input(InputType.Text, attrs = { classes("grow"); attr("aria-label", "Time zone"); attr("placeholder", "e.g. America/Phoenix"); value(zone); onInput { zone = it.value } })
                Button(attrs = { classes("btn", "tonal"); if (model.busy || zone == (h.timeZone ?: "")) disabled(); onClick { scope.launch { model.setTimeZone(zone) } } }) { Text("Save") }
            }
            if (browserZone != null && browserZone != h.timeZone) {
                Button(attrs = { classes("btn", "text"); onClick { zone = browserZone } }) { Text("Use this browser's: $browserZone") }
            }
        }
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Household dislikes") }
            P(attrs = { classes("small", "muted") }) { Text("Words that keep a recipe out of generated plans, separated by commas.") }
            TextArea(attrs = { attr("aria-label", "Dislikes"); attr("rows", "3"); value(dislikes); onInput { dislikes = it.value } })
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("btn", "tonal"); if (model.busy) disabled(); onClick { scope.launch { model.setDislikes(dislikes) } } }) { Text("Save") }
            }
        }
    }
}

/**
 * Meals and ingredients as spreadsheet files (CSV) for the days picked: the household's, or a trip's party when
 * somebody is travelling. It opens on this week and on the signed-in person's own plan.
 */
@Composable
private fun ExportCard(h: Household, me: WebMe) {
    val model = remember { ExportModel(me.today, me.tripIn(h), ExportModel.prefersUs(window.navigator.language)) }
    val trips = Trips.trips(h)
    var other by remember { mutableStateOf(false) }
    Div(attrs = { classes("card", "stack") }) {
        H3 { Text("Export to a spreadsheet") }
        P(attrs = { classes("small", "muted") }) { Text("Meals and ingredients for the days you pick.") }
        Div(attrs = { classes("row") }) {
            Div(attrs = { classes("field") }) {
                Label(forId = "x-from") { Text("From") }
                Input(InputType.Date, attrs = { id("x-from"); value(model.from); onInput { model.pickFrom(it.value) } })
            }
            Div(attrs = { classes("field") }) {
                Label(forId = "x-to") { Text("To") }
                Input(InputType.Date, attrs = { id("x-to"); value(model.to); onInput { model.pickTo(it.value) } })
            }
        }
        if (trips.isNotEmpty()) Div(attrs = { classes("row"); attr("role", "group"); attr("aria-label", "Whose meals") }) {
            Button(attrs = { classes("chip"); if (model.trip == null) classes("on"); onClick { model.trip = null } }) { Text("Household") }
            trips.forEach { t -> Button(attrs = { classes("chip"); if (model.trip == t.id) classes("on"); onClick { model.trip = t.id } }) { Text(Trips.label(t)) } }
        }
        Div(attrs = { classes("row"); attr("role", "group"); attr("aria-label", "Units") }) {
            Button(attrs = { classes("chip"); if (model.us) classes("on"); onClick { model.us = true } }) { Text("oz and lb") }
            Button(attrs = { classes("chip"); if (!model.us) classes("on"); onClick { model.us = false } }) { Text("grams") }
        }
        model.problem?.let { msg -> P(attrs = { classes("error", "small") }) { Text(msg) } }
        Div(attrs = { classes("row") }) {
            if (model.valid) A(href = model.workbookHref(), attrs = { classes("btn", "tonal"); attr("download", model.workbookName(h)) }) { Text("Download spreadsheet") }
            else Button(attrs = { classes("btn", "tonal"); disabled() }) { Text("Download spreadsheet") }
            Button(attrs = { classes("btn", "text"); attr("aria-expanded", other.toString()); onClick { other = !other } }) { Text(if (other) "Other formats ▴" else "Other formats ▾") }
        }
        P(attrs = { classes("small", "muted") }) { Text("One file with a sheet each for the meals, the ingredients for each meal, each person's portion and the totals, ready to open in Excel, Numbers or Google Sheets.") }
        if (other) {
            P(attrs = { classes("small", "muted") }) { Text("Plain CSV text files, one table each. The Grams columns are always grams.") }
            Div(attrs = { classes("row") }) {
                io.github.wellnoted.batchwise.core.export.ExportSheet.entries.forEach { sheet ->
                    if (model.valid) A(href = model.href(sheet), attrs = { classes("btn", "outlined"); attr("download", model.fileName(sheet, h)) }) { Text(sheet.title + " (CSV)") }
                    else Button(attrs = { classes("btn", "outlined"); disabled() }) { Text(sheet.title + " (CSV)") }
                }
            }
        }
    }
}

// ---- Stores and categories ----

@Composable
private fun StoresTab(model: SettingsModel, h: Household) {
    val scope = rememberCoroutineScope()
    var newStore by remember { mutableStateOf("") }
    var newCat by remember { mutableStateOf("") }
    var newEmoji by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<String?>(null) }
    var renameTo by remember { mutableStateOf("") }
    Div(attrs = { classes("grid", "wide") }) {
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Stores") }
            P(attrs = { classes("small", "muted") }) { Text("Where the shopping list sends things. The default store gets everything not routed elsewhere.") }
            Ul(attrs = { classes("list") }) {
                h.stores.forEach { s ->
                    Li {
                        if (renaming == s.id) {
                            Input(InputType.Text, attrs = { classes("grow"); attr("aria-label", "Store name"); value(renameTo); onInput { renameTo = it.value }; ref { it.focus(); onDispose { } } })
                            Button(attrs = { classes("btn", "text"); onClick { scope.launch { if (model.renameStore(s, renameTo)) renaming = null } } }) { Text("Save") }
                        } else {
                            Span(attrs = { classes("grow") }) {
                                Text(s.name)
                                if (h.routing.defaultStoreId == s.id) Span(attrs = { classes("chip", "on") }) { Text("Default") }
                            }
                            if (h.routing.defaultStoreId != s.id) Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.setDefaultStore(s) } } }) { Text("Make default") }
                            Button(attrs = { classes("btn", "text"); onClick { renaming = s.id; renameTo = s.name } }) { Text("Rename") }
                            if (h.routing.defaultStoreId != s.id) Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.removeStore(s) } } }) { Text("Remove") }
                        }
                    }
                }
            }
            model.missingStores.takeIf { it.isNotEmpty() }?.let { missing ->
                Div(attrs = { classes("banner", "stack") }) {
                    P(attrs = { classes("small") }) { Text("Foods are sent to ${if (missing.size == 1) "a store" else "stores"} that ${if (missing.size == 1) "isn't" else "aren't"} in this list. Add ${if (missing.size == 1) "it" else "them"} back with a name:") }
                    missing.forEach { id -> MissingStoreRow(model, id) }
                }
            }
            Div(attrs = { classes("row") }) {
                Input(InputType.Text, attrs = { classes("grow"); attr("aria-label", "New store"); attr("placeholder", "e.g. H Mart"); value(newStore); onInput { newStore = it.value } })
                Button(attrs = { classes("btn", "tonal"); if (newStore.isBlank() || model.busy) disabled(); onClick { scope.launch { if (model.addStore(newStore)) newStore = "" } } }) { Text("Add store") }
            }
        }
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Categories") }
            P(attrs = { classes("small", "muted") }) { Text("The kitchen's and the list's sections, in order. Built-in ones can be renamed or hidden; your own can be removed.") }
            Ul(attrs = { classes("list", "categories") }) {
                val cats = model.categories
                cats.forEachIndexed { i, c -> CategoryRow(model, c, first = i == 0, last = i == cats.lastIndex) }
            }
            Div(attrs = { classes("row") }) {
                Input(InputType.Text, attrs = { classes("qty"); attr("aria-label", "Emoji"); attr("placeholder", "🛒"); value(newEmoji); onInput { newEmoji = it.value } })
                Input(InputType.Text, attrs = { classes("grow"); attr("aria-label", "New category"); attr("placeholder", "e.g. Baking"); value(newCat); onInput { newCat = it.value } })
                Button(attrs = { classes("btn", "tonal"); if (newCat.isBlank() || model.busy) disabled(); onClick { scope.launch { if (model.addCategory(newCat, newEmoji)) { newCat = ""; newEmoji = "" } } } }) { Text("Add") }
            }
        }
    }
}

@Composable
private fun MissingStoreRow(model: SettingsModel, id: String) {
    val scope = rememberCoroutineScope()
    var name by remember(id) { mutableStateOf(id.replace('-', ' ').replaceFirstChar { it.uppercase() }) }
    Div(attrs = { classes("row") }) {
        Span(attrs = { classes("chip") }) { Text(id) }
        Input(InputType.Text, attrs = { classes("grow"); attr("aria-label", "Name for $id"); value(name); onInput { name = it.value } })
        Button(attrs = { classes("btn", "tonal"); if (name.isBlank() || model.busy) disabled(); onClick { scope.launch { model.restoreStore(id, name) } } }) { Text("Add") }
    }
}

@Composable
private fun CategoryRow(model: SettingsModel, c: StoreCategoryDef, first: Boolean, last: Boolean) {
    val scope = rememberCoroutineScope()
    var name by remember(c) { mutableStateOf(c.name) }
    var emoji by remember(c) { mutableStateOf(c.emoji) }
    Li(attrs = { if (c.hidden) classes("hidden-cat") }) {
        Input(InputType.Text, attrs = { classes("qty"); attr("aria-label", "Emoji for ${c.name}"); value(emoji); onInput { emoji = it.value } })
        Input(InputType.Text, attrs = { classes("grow"); attr("aria-label", "Name of ${c.name}"); value(name); onInput { name = it.value } })
        if ((name.isNotBlank() && name.trim() != c.name) || (emoji.isNotBlank() && emoji.trim() != c.emoji)) {
            Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.saveCategory(c.copy(name = name.trim(), emoji = emoji.trim())) } } }) { Text("Save") }
        }
        Button(attrs = { classes("btn", "text"); if (first) disabled(); attr("title", "Move up"); onClick { scope.launch { model.moveCategory(c, -1) } } }) { Text("↑") }
        Button(attrs = { classes("btn", "text"); if (last) disabled(); attr("title", "Move down"); onClick { scope.launch { model.moveCategory(c, 1) } } }) { Text("↓") }
        if (c.builtIn) {
            Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.saveCategory(c.copy(hidden = !c.hidden)) } } }) { Text(if (c.hidden) "Show" else "Hide") }
        } else {
            Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.removeCategory(c) } } }) { Text("Remove") }
        }
    }
}

// ---- Products ----

@Composable
private fun ProductsTab(model: ProductsModel, h: Household) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { model.load() }
    LaunchedEffect(model.note) { if (model.note != null) { kotlinx.coroutines.delay(3000); model.note = null } }
    P(attrs = { classes("small", "muted") }) {
        Text("Foods your recipes use that have no product at the store they're bought from, most-planned first. A product sets the package size for the list, the price, and what goes in the cart.")
    }
    model.note?.let { Div(attrs = { classes("banner") }) { Text("Mapped: $it") } }
    model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    val storeNames = h.stores.associate { it.id to it.name }
    Div(attrs = { classes("recipes-split") }) {
        Div(attrs = { classes("stack") }) {
            val list = model.unmapped
            when {
                list == null -> P(attrs = { classes("muted") }) { Text("Loading…") }
                list.isEmpty() -> P(attrs = { classes("muted") }) { Text("Every food has a product.") }
                else -> Ul(attrs = { classes("list", "items") }) {
                    list.forEach { f ->
                        Li(attrs = { if (model.food == f) classes("selected") }) {
                            Div(attrs = { classes("grow") }) {
                                P { Text(f.name) }
                                P(attrs = { classes("muted", "small") }) {
                                    Text("${storeNames[f.storeId] ?: f.storeId} · ${f.recipes} recipe${if (f.recipes == 1) "" else "s"}" + if (f.plannedRecipes > 0) " · ${f.plannedRecipes} planned" else "")
                                }
                            }
                            Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.pick(f) } } }) { Text("Find") }
                            Button(attrs = { classes("btn", "text"); attr("title", "Always on hand, never bought"); onClick { scope.launch { model.keepAtHome(f) } } }) { Text("Always at home") }
                        }
                    }
                }
            }
        }
        val f = model.food
        if (f != null) Div(attrs = { classes("card", "stack") }) {
            Div(attrs = { classes("row") }) {
                H3(attrs = { classes("grow") }) { Text(f.name) }
                Button(attrs = { classes("btn", "text"); onClick { model.close() } }) { Text("Close") }
            }
            Div(attrs = { classes("row") }) {
                listOf("walmart" to "Walmart", "kroger" to "Kroger").forEach { (id, label) ->
                    Button(attrs = { classes("chip"); if (model.store == id) classes("on"); onClick { model.store = id; scope.launch { model.search() } } }) { Text(label) }
                }
            }
            Div(attrs = { classes("row") }) {
                Input(InputType.Search, attrs = {
                    classes("grow"); attr("aria-label", "Search the store"); value(model.query); onInput { model.query = it.value }
                    onKeyDown { e -> if ((e.nativeEvent as org.w3c.dom.events.KeyboardEvent).key == "Enter") scope.launch { model.search() } }
                })
                Button(attrs = { classes("btn", "tonal"); if (model.busy) disabled(); onClick { scope.launch { model.search() } } }) { Text("Search") }
            }
            val results = model.results
            when {
                model.busy && results == null -> P(attrs = { classes("muted") }) { Text("Searching…") }
                results == null -> Unit
                results.isEmpty() -> P(attrs = { classes("muted") }) { Text("Nothing found. Try other words.") }
                else -> Ul(attrs = { classes("list") }) {
                    results.forEach { q ->
                        Li {
                            Div(attrs = { classes("grow") }) {
                                P { Text(q.name) }
                                P(attrs = { classes("muted", "small") }) {
                                    Text(listOfNotNull(
                                        q.priceCents?.let(::money),
                                        q.unitPriceCents?.let { u -> "${money(u.roundToInt().toLong())} / ${q.unitPriceUnit ?: "unit"}" },
                                        q.available?.takeIf { !it }?.let { "out of stock" },
                                    ).joinToString(" · "))
                                }
                            }
                            Button(attrs = { classes("btn", "tonal"); if (model.busy) disabled(); onClick { scope.launch { model.map(q) } } }) { Text("Use this") }
                        }
                    }
                }
            }
        }
    }
}

// ---- Devices ----

@Composable
private fun DevicesTab(model: SettingsModel, h: Household, me: WebMe) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { model.loadDevices() }
    var person by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    var renameTo by remember { mutableStateOf("") }
    var revoking by remember { mutableStateOf<DeviceInfo?>(null) }
    val names = h.people.associate { it.id to it.name }
    Div(attrs = { classes("grid", "wide") }) {
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Signed in") }
            val list = model.devices
            if (list == null) P(attrs = { classes("muted") }) { Text("Loading…") } else Ul(attrs = { classes("list") }) {
                list.sortedWith(compareByDescending<DeviceInfo> { it.admin }.thenBy { it.name.lowercase() }).forEach { d ->
                    Li {
                        Div(attrs = { classes("grow") }) {
                            if (renaming == d.id) {
                                Input(InputType.Text, attrs = { attr("aria-label", "Device name"); value(renameTo); onInput { renameTo = it.value } })
                            } else P {
                                Text(d.name)
                                if (d.id == me.deviceId) Span(attrs = { classes("chip", "on") }) { Text("This browser") }
                            }
                            P(attrs = { classes("muted", "small") }) {
                                Text(listOfNotNull(
                                    when { d.browser -> "Browser"; d.admin -> "Phone"; else -> "Assistant" },
                                    d.personId?.let { names[it] ?: it },
                                    "since " + kotlin.js.Date(d.createdAt).let { if (it.getTime().isNaN()) d.createdAt.take(10) else it.toLocaleDateString() },
                                ).joinToString(" · "))
                            }
                        }
                        if (renaming == d.id) {
                            Button(attrs = { classes("btn", "text"); onClick { scope.launch { if (model.renameDevice(d, renameTo)) renaming = null } } }) { Text("Save") }
                        } else {
                            Button(attrs = { classes("btn", "text"); onClick { renaming = d.id; renameTo = d.name } }) { Text("Rename") }
                            if (d.id != me.deviceId) Button(attrs = { classes("btn", "text"); onClick { revoking = d } }) { Text("Sign out") }
                        }
                    }
                }
            }
        }
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Add a phone") }
            val offer = model.pairing
            if (offer?.qrSvg != null) {
                P(attrs = { classes("small", "muted") }) { Text("In the BatchWise app on the new phone, choose to connect to a server and scan this. It works once, for 10 minutes.") }
                Img(src = "data:image/svg+xml;base64," + window.btoa(offer.qrSvg), alt = "Pairing QR code", attrs = { classes("qr") })
                P(attrs = { classes("small", "muted") }) { Text("For ${offer.personId?.let { names[it] } ?: "the household"} · ${offer.serverUrl}") }
                Button(attrs = { classes("btn", "text"); onClick { model.closePairing() } }) { Text("Done") }
            } else {
                P(attrs = { classes("small", "muted") }) { Text("Show a QR code for a new phone to scan. Pick whose phone it is, or leave it for the household.") }
                Div(attrs = { classes("row") }) {
                    Button(attrs = { classes("chip"); if (person == null) classes("on"); onClick { person = null } }) { Text("Household") }
                    h.people.filter { it.kind == PersonKind.MEMBER }.forEach { p ->
                        Button(attrs = { classes("chip"); if (person == p.id) classes("on"); onClick { person = p.id } }) { Text(p.name) }
                    }
                }
                Button(attrs = { classes("btn", "tonal"); if (model.busy) disabled(); onClick { scope.launch { model.pairPhone(person) } } }) { Icon("i-qr"); Text("Show a pairing code") }
                P(attrs = { classes("small", "muted") }) { Text("The phone connects to the address this page is open on, so open it on the tailnet address the phone can reach.") }
            }
        }
    }
    revoking?.let { d ->
        Dialog("Sign out ${d.name}?", { revoking = null }) {
            P { Text("Its access ends now. A phone would need pairing again; an assistant would need a new token.") }
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("btn"); if (model.busy) disabled(); onClick { scope.launch { if (model.revokeDevice(d)) revoking = null } } }) { Text("Sign out") }
                Button(attrs = { classes("btn", "text"); onClick { revoking = null } }) { Text("Cancel") }
            }
        }
    }
}
