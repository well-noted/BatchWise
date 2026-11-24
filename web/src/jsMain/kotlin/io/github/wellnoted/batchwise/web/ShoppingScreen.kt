package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.Household
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Ul

/** Shopping: the list for the days chosen, each store a column of sections. */
@Composable
fun ShoppingScreen(model: ShoppingModel, household: Household) {
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var cart by remember { mutableStateOf<CartOutcome?>(null) }
    var asText by remember { mutableStateOf(false) }
    val storeNames = household.stores.associate { it.id to it.name }
    val providers = household.stores.mapNotNull { it.cartProviderId }.toSet()
    LaunchedEffect(Unit) { model.load() }
    LaunchedEffect(model.note) { if (model.note != null) { delay(3000); model.note = null } }

    Div(attrs = { classes("page-head") }) {
        Div(attrs = { classes("grow") }) {
            H1 { Text("Shopping") }
            P(attrs = { classes("muted") }) { Text("For ${Week.label(model.from)} to ${Week.label(model.to)}") }
        }
        Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.shiftWeeks(-1) } } }) { Text("‹ Previous") }
        Button(attrs = { classes("btn", "outlined"); onClick { picking = true } }) { Text("Dates") }
        Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.shiftWeeks(1) } } }) { Text("Next ›") }
    }
    if (model.onTrip) P(attrs = { classes("muted", "small") }) {
        Text("Your trip's list: the meals planned for your party and what you add here. It leaves out what's at home and the household's items.")
    }
    Div(attrs = { classes("row", "tabs") }) {
        Button(attrs = { classes("btn", "tonal"); onClick { adding = true } }) { Text("Add an item") }
        if ("walmart" in providers) Button(attrs = { classes("btn", "outlined"); if (model.busy) disabled(); onClick { scope.launch { cart = model.walmart() } } }) { Icon("i-shopping"); Text("Walmart cart") }
        if ("kroger" in providers) Button(attrs = { classes("btn", "outlined"); if (model.busy) disabled(); onClick { scope.launch { cart = model.kroger() } } }) { Icon("i-shopping"); Text("Kroger cart") }
        Button(attrs = { classes("btn", "text"); onClick { asText = true } }) { Text("As text") }
        if (model.checked.isNotEmpty()) {
            if (!model.onTrip) Button(attrs = { classes("btn"); if (model.busy) disabled(); onClick { scope.launch { model.putAwayChecked() } } }) { Text("Put away ${model.checked.size} checked") }
            Button(attrs = { classes("btn", "text"); onClick { model.clearChecks() } }) { Text("Uncheck all") }
        }
    }
    model.note?.let { Div(attrs = { classes("banner") }) { Text(it) } }
    model.error?.let { msg ->
        Div(attrs = { classes("banner", "error", "row") }) {
            Span(attrs = { classes("grow") }) { Text(msg) }
            Button(attrs = { classes("btn", "text"); onClick { model.error = null } }) { Text("Dismiss") }
        }
    }
    P(attrs = { classes("small", "muted") }) { Text("Check-offs are kept in this browser for now; phones keep their own until the household list is shared.") }

    val list = model.list
    if (list == null) { P(attrs = { classes("muted") }) { Text("Loading…") }; return }
    list.problems.forEach { Div(attrs = { classes("banner") }) { Text(it) } }
    if (list.stores.isEmpty()) P(attrs = { classes("muted") }) { Text("Nothing to buy for these days.") }

    Div(attrs = { classes("store-columns") }) {
        list.stores.forEach { (store, sections) ->
            Div(attrs = { classes("card", "stack", "store") }) {
                H2 { Text(storeLabel(storeNames, store)) }
                sections.forEach { (section, lines) ->
                    H3(attrs = { classes("section") }) { Text(section) }
                    Ul(attrs = { classes("list", "shop-lines") }) {
                        lines.forEach { l -> ShopLine(model, l, store, household) }
                    }
                }
            }
        }
    }
    if (list.homeCooked.isNotEmpty() || list.onHand.isNotEmpty() || list.coveredByInventory.isNotEmpty() || list.notes.isNotEmpty()) {
        Div(attrs = { classes("card", "stack") }) {
            if (list.homeCooked.isNotEmpty()) {
                H3 { Text("Cook at home first") }
                Ul(attrs = { classes("list") }) { list.homeCooked.forEach { Li { Text(it.text) } } }
            }
            if (list.coveredByInventory.isNotEmpty()) P(attrs = { classes("small", "muted") }) { Text("Already at home: " + list.coveredByInventory.joinToString()) }
            if (list.onHand.isNotEmpty()) P(attrs = { classes("small", "muted") }) { Text("Always kept at home: " + list.onHand.joinToString()) }
            list.notes.forEach { P(attrs = { classes("small", "muted") }) { Text(it) } }
        }
    }

    if (adding) AddExtraDialog(model) { adding = false }
    if (picking) DatesDialog(model) { picking = false }
    if (asText) Dialog("The list as text", { asText = false }) {
        TextArea(model.asText(storeNames), attrs = { attr("rows", "16"); attr("readonly", ""); classes("as-text") })
        P(attrs = { classes("small", "muted") }) { Text("Select it all with Ctrl+A and copy.") }
    }
    cart?.let { c -> CartDialog(c) { cart = null } }
}

@Composable
private fun ShopLine(model: ShoppingModel, l: ListLine, store: String, household: Household) {
    val scope = rememberCoroutineScope()
    val done = l.key in model.checked
    Li(attrs = { classes("shop-line"); if (done) classes("done") }) {
        Label(attrs = { classes("eat", "grow") }) {
            Input(InputType.Checkbox, attrs = { checked(done); onChange { model.toggle(l.key) } })
            Div {
                P { Text(l.name) }
                val detail = listOfNotNull(l.buy ?: l.need, l.atHome.joinToString().takeIf { it.isNotEmpty() }, l.notes.joinToString().takeIf { it.isNotEmpty() }).joinToString(" · ")
                if (detail.isNotEmpty()) P(attrs = { classes("small", "muted") }) { Text(detail) }
                if (l.pantryCheck) Span(attrs = { classes("chip") }) { Text("Check the pantry first") }
            }
        }
        if (l.extraIds.isNotEmpty()) {
            Button(attrs = { classes("btn", "text"); attr("aria-label", "Remove ${l.name}"); onClick { scope.launch { model.removeExtras(l) } } }) { Text("✕") }
        }
        if (l.foodId != null) {
            Select(attrs = {
                classes("compact"); attr("aria-label", "Where to get ${l.name}")
                onChange { e ->
                    val v = e.value ?: return@onChange
                    val target = if (v == "default") null else v
                    scope.launch { model.route(l, target, household.stores.firstOrNull { it.id == v }?.name ?: "the usual store") }
                }
            }) {
                Option("", attrs = { attr("selected", ""); attr("disabled", "") }) { Text("Buy at…") }
                household.stores.filter { it.id != store }.forEach { s -> Option(s.id) { Text(s.name) } }
                Option("default") { Text("The usual store") }
                Option("home") { Text("Have at home, don't buy") }
            }
        }
    }
}

@Composable
private fun AddExtraDialog(model: ShoppingModel, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    Dialog("Add to the list", onClose) {
        P(attrs = { classes("small", "muted") }) { Text("Something no recipe asks for. It stays on the list until you take it off.") }
        Div(attrs = { classes("field") }) {
            Label { Text("What") }
            Input(InputType.Text, attrs = { attr("placeholder", "e.g. paper towels"); value(name); onInput { name = it.value }; ref { it.focus(); onDispose {} } })
        }
        Div(attrs = { classes("field") }) {
            Label { Text("Note (optional)") }
            Input(InputType.Text, attrs = { attr("placeholder", "e.g. the big pack"); value(note); onInput { note = it.value } })
        }
        Button(attrs = { classes("btn"); if (name.isBlank() || model.busy) disabled(); onClick { scope.launch { if (model.addExtra(name, note)) onClose() } } }) { Text("Add") }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

@Composable
private fun DatesDialog(model: ShoppingModel, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var from by remember { mutableStateOf(model.from) }
    var to by remember { mutableStateOf(model.to) }
    Dialog("Shopping for", onClose) {
        Div(attrs = { classes("row") }) {
            Div(attrs = { classes("field") }) { Label { Text("From") }; Input(InputType.Date, attrs = { value(from); onInput { from = it.value } }) }
            Div(attrs = { classes("field") }) { Label { Text("To") }; Input(InputType.Date, attrs = { value(to); onInput { to = it.value } }) }
        }
        if (from > to) P(attrs = { classes("error", "small") }) { Text("The first day is after the last.") }
        Button(attrs = { classes("btn"); if (from > to || from.isEmpty() || to.isEmpty()) disabled(); onClick { scope.launch { model.range(from, to); onClose() } } }) { Text("Use these dates") }
    }
}

@Composable
private fun CartDialog(c: CartOutcome, onClose: () -> Unit) {
    var opened by remember { mutableStateOf(0) }
    Dialog(c.title, onClose) {
        if (c.urls.isNotEmpty()) {
            P { Text(if (c.urls.size == 1) "Open this link to put the list in your Walmart cart:" else "Walmart takes ${c.urls.size} links for this list. Open each:") }
            c.urls.forEachIndexed { i, u ->
                A(href = u, attrs = { classes("btn", "tonal"); attr("target", "_blank"); attr("rel", "noopener noreferrer"); onClick { opened = maxOf(opened, i + 1) } }) {
                    Text(if (c.urls.size == 1) "Open Walmart cart" else "Link ${i + 1} of ${c.urls.size}")
                }
            }
            if (opened > 0) P(attrs = { classes("small", "muted") }) { Text("Opened $opened of ${c.urls.size}.") }
        }
        if (c.added.isNotEmpty()) {
            P(attrs = { classes("small") }) { Text(if (c.urls.isNotEmpty()) "Sending:" else "Added:") }
            Ul(attrs = { classes("list") }) { c.added.forEach { Li { Text(it) } } }
        }
        if (c.urls.isEmpty() && c.added.isEmpty() && c.connectUrl == null) P { Text("Nothing new to add for these days.") }
        if (c.unmapped.isNotEmpty()) P(attrs = { classes("small", "muted") }) { Text("Not linked to a product there yet: " + c.unmapped.joinToString()) }
        c.notes.forEach { P(attrs = { classes("small", "muted") }) { Text(it) } }
        c.connectUrl?.let { url ->
            P { Text("Kroger isn't connected yet. Sign in to Kroger once, then send again.") }
            A(href = url, attrs = { classes("btn"); attr("target", "_blank"); attr("rel", "noopener noreferrer") }) { Text("Connect Kroger") }
        }
    }
}
