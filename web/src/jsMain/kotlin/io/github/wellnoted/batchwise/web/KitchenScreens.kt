package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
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
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLInputElement

/** Kitchen: storage areas beside their items, and what's soon, cookable or being made. */
@Composable
fun KitchenScreen(model: KitchenModel, router: Router) {
    val scope = rememberCoroutineScope()
    var puttingAway by remember { mutableStateOf(false) }
    var addingArea by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.load() }
    LaunchedEffect(model.note) { if (model.note != null) { delay(3000); model.note = null } }

    Div(attrs = { classes("page-head") }) {
        H1(attrs = { classes("grow") }) { Text("Kitchen") }
        Button(attrs = { classes("btn", "outlined"); onClick { addingArea = true } }) { Text("Add area") }
        Button(attrs = { classes("btn", "tonal"); onClick { puttingAway = true } }) { Icon("i-kitchen"); Text("Put away a shop") }
    }
    Div(attrs = { classes("row", "tabs") }) {
        KitchenView.entries.forEach { v ->
            Button(attrs = { classes("chip"); if (model.view == v) classes("on"); onClick { scope.launch { model.show(v) } } }) { Text(v.label) }
        }
    }
    model.note?.let { Div(attrs = { classes("banner") }) { Text(it) } }
    model.error?.let { msg ->
        Div(attrs = { classes("banner", "error", "row") }) {
            Span(attrs = { classes("grow") }) { Text(msg) }
            Button(attrs = { classes("btn", "text"); onClick { model.error = null } }) { Text("Dismiss") }
        }
    }

    when (model.view) {
        KitchenView.ITEMS, KitchenView.SOON -> Div(attrs = { classes("kitchen-split") }) {
            AreaList(model)
            Div(attrs = { classes("stack") }) {
                Div(attrs = { classes("field") }) {
                    Input(InputType.Search, attrs = { attr("placeholder", "Find an item"); attr("aria-label", "Find an item"); value(model.filter); onInput { model.filter = it.value } })
                }
                val items = model.items
                when {
                    items == null -> P(attrs = { classes("muted") }) { Text("Loading…") }
                    model.shown.isEmpty() -> P(attrs = { classes("muted") }) { Text(if (model.view == KitchenView.SOON) "Nothing needs using in the next 5 days." else "Nothing here.") }
                    else -> Ul(attrs = { classes("list", "items") }) { model.shown.forEach { ItemRow(model, it) } }
                }
            }
        }
        KitchenView.COOK -> CookableList(model, router)
        KitchenView.BATCHES -> BatchList(model)
    }

    if (puttingAway) PutAwayDialog(model) { puttingAway = false }
    if (addingArea) AddAreaDialog(model) { addingArea = false }
}

@Composable
private fun AreaList(model: KitchenModel) {
    val counts = model.items.orEmpty().groupingBy { it.areaId }.eachCount()
    Ul(attrs = { classes("list", "area-list") }) {
        Li(attrs = { if (model.area == null) classes("on"); onClick { model.area = null } }) {
            Span(attrs = { classes("grow") }) { Text("Everything") }
            Span(attrs = { classes("small", "muted") }) { Text(model.items.orEmpty().size.toString()) }
        }
        model.areas.forEach { a ->
            Li(attrs = { if (model.area == a.id) classes("on"); onClick { model.area = a.id } }) {
                Div(attrs = { classes("grow") }) {
                    P { Text(a.name) }
                    P(attrs = { classes("small", "muted") }) { Text(a.type.replaceFirstChar { it.uppercase() }) }
                }
                Span(attrs = { classes("small", "muted") }) { Text((counts[a.id] ?: 0).toString()) }
            }
        }
    }
}

@Composable
private fun ItemRow(model: KitchenModel, item: KitchenItem) {
    val scope = rememberCoroutineScope()
    var confirmRemove by remember(item.id) { mutableStateOf(false) }
    Li(attrs = { classes("item"); if (item.level == StockLevel.OUT) classes("out") }) {
        if (item.photoUrl != null) {
            Img(src = item.photoUrl, alt = "", attrs = {
                classes("thumb")
                addEventListener("error") { e -> (e.target as? org.w3c.dom.HTMLElement)?.style?.display = "none" }
            })
        } else {
            Span(attrs = { classes("thumb", "emoji"); attr("aria-hidden", "true") }) { Text(item.categoryEmoji ?: "") }
        }
        Div(attrs = { classes("grow") }) {
            P { Text(item.name) }
            P(attrs = { classes("small", "muted") }) {
                Text(listOfNotNull(item.area?.name, item.recipeTitle?.takeIf { it != item.name }, item.note, item.hint).joinToString(" · "))
            }
        }
        // The count: whole units, as people say them ("2 cans"). Items kept by level only have none.
        Div(attrs = { classes("count") }) {
            if (item.quantity != null) {
                Button(attrs = { classes("btn", "text", "step"); attr("aria-label", "One less ${item.name}"); if (model.busy) disabled(); onClick { scope.launch { model.adjust(item, -1.0) } } }) { Text("−") }
                Span { Text(item.countText.orEmpty()) }
                Button(attrs = { classes("btn", "text", "step"); attr("aria-label", "One more ${item.name}"); if (model.busy) disabled(); onClick { scope.launch { model.adjust(item, 1.0) } } }) { Text("+") }
            }
        }
        Select(attrs = {
            classes("compact"); attr("aria-label", "How much is left")
            onChange { e -> StockLevel.entries.firstOrNull { it.name == e.value }?.let { l -> scope.launch { model.level(item, l) } } }
        }) {
            StockLevel.entries.forEach { l -> Option(l.name, attrs = { if (item.level == l) attr("selected", "") }) { Text(KitchenModel.levelLabel(l)) } }
        }
        Div(attrs = { classes("useby", item.freshness) }) {
            Span(attrs = { attr("title", (item.useBy?.let { "Use by $it" } ?: "") + if (item.estimated) " (estimated: ${item.basis})" else " (from the pack)") }) {
                Text(item.useByText ?: "")
            }
            Input(InputType.Date, attrs = {
                classes("compact"); attr("aria-label", "Use-by date on the pack")
                item.useBy?.let { value(it) }
                onChange { e -> scope.launch { model.useBy(item, e.value.ifEmpty { null }) } }
            })
        }
        Select(attrs = {
            classes("compact"); attr("aria-label", "Move to")
            onChange { e -> e.value?.takeIf { it.isNotEmpty() }?.let { to -> scope.launch { model.move(item, to) } } }
        }) {
            Option("", attrs = { attr("selected", "") }) { Text(if (item.canFreeze) "Move or freeze…" else "Move…") }
            model.areas.filter { it.id != item.areaId }.forEach { a -> Option(a.id) { Text(a.name) } }
        }
        Label(attrs = { classes("btn", "text", "file-btn"); attr("title", "Photo") }) {
            Text(if (item.hasPhoto) "Photo ✓" else "Photo")
            Input(InputType.File, attrs = {
                attr("accept", "image/jpeg,image/png,image/webp")
                onChange { e ->
                    val file = (e.target as HTMLInputElement).files?.item(0) ?: return@onChange
                    scope.launch { model.photo { uploadItemPhoto(item.id, file) } }
                }
            })
        }
        if (confirmRemove) {
            Button(attrs = { classes("btn", "danger"); onClick { scope.launch { model.remove(item) } } }) { Text("Remove") }
            Button(attrs = { classes("btn", "text"); onClick { confirmRemove = false } }) { Text("Keep") }
        } else {
            Button(attrs = { classes("btn", "text"); attr("aria-label", "Remove ${item.name}"); onClick { confirmRemove = true } }) { Text("✕") }
        }
    }
}

@Composable
private fun CookableList(model: KitchenModel, router: Router) {
    val list = model.cookable ?: run { P(attrs = { classes("muted") }) { Text("Loading…") }; return }
    if (list.isEmpty()) { P(attrs = { classes("muted") }) { Text("Nothing can be made from what's here right now.") }; return }
    P(attrs = { classes("small", "muted") }) { Text("Recipes you can make from what's in the kitchen, those using things that go off soonest first.") }
    // The phone's groups, with drinks (bottles in the kitchen count as "recipes") kept to the end.
    val (drinks, meals) = list.partition { it.recipeId.startsWith("drink:") }
    val (ready, almost) = meals.partition { it.readiness == "READY" }
    listOf("Ready now" to ready, "Missing one or two things" to almost, "Drinks" to drinks).filter { it.second.isNotEmpty() }.forEach { (title, group) ->
        H3 { Text(title) }
        Div(attrs = { classes("grid") }) {
            group.forEach { c ->
                Div(attrs = { classes("card", "stack", "cookable") }) {
                    P { Text(c.title) }
                    P(attrs = { classes("small") }) {
                        Text(if (c.missing.isEmpty()) "Everything's here" else "Missing " + c.missing.joinToString { it.name })
                    }
                    val soon = c.uses.filter { it.daysLeft != null && it.daysLeft <= 5 }
                    if (soon.isNotEmpty()) P(attrs = { classes("small", "muted") }) {
                        Text("Uses up " + soon.joinToString { u -> u.name + " (${u.daysLeft} d)" })
                    }
                    c.check.takeIf { it.isNotEmpty() }?.let { P(attrs = { classes("small", "muted") }) { Text("Check you have: " + it.joinToString()) } }
                    Button(attrs = { classes("btn", "text"); onClick { router.go(Place.Recipes, c.recipeId) } }) { Text("Open recipe") }
                }
            }
        }
    }
}

@Composable
private fun BatchList(model: KitchenModel) {
    val scope = rememberCoroutineScope()
    val list = model.processes ?: run { P(attrs = { classes("muted") }) { Text("Loading…") }; return }
    if (list.isEmpty()) { P(attrs = { classes("muted") }) { Text("Nothing's being made right now. Start ferments and other batches on the phone for now.") }; return }
    Div(attrs = { classes("grid") }) {
        list.forEach { p ->
            Div(attrs = { classes("card", "stack") }) {
                H3 { Text(p.name) }
                P(attrs = { classes("small") }) { Text("${p.stage} · stage ${p.stageIndex + 1} of ${p.stages} · day ${p.day} of ${p.minDays}${p.maxDays?.let { "–$it" } ?: ""}") }
                when {
                    p.overdueDays != null && p.overdueDays > 0 -> P(attrs = { classes("small", "error") }) { Text("${p.overdueDays} day${if (p.overdueDays == 1) "" else "s"} overdue") }
                    p.readyToMoveOn -> P(attrs = { classes("small") }) { Text("Ready for the next stage") }
                    p.pastLongest -> P(attrs = { classes("small", "error") }) { Text("Past its longest time") }
                }
                Div(attrs = { classes("row") }) {
                    p.nextStage?.let { next -> Button(attrs = { classes("btn", "tonal"); if (model.busy) disabled(); onClick { scope.launch { model.process(p, "advance") } } }) { Text("On to $next") } }
                    if (p.nextStage == null) Button(attrs = { classes("btn", "tonal"); if (model.busy) disabled(); onClick { scope.launch { model.process(p, "finish") } } }) { Text("Finish") }
                    Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); onClick { scope.launch { model.process(p, "discard") } } }) { Text("Discard") }
                }
            }
        }
    }
}

/** A line of a shop being put away: a name, how many, and optionally where. */
private data class ShopLine(val name: String = "", val count: String = "1", val unit: MeasureUnit = MeasureUnit.ITEM, val area: String = "", val barcode: String? = null, val foodId: String? = null)

@Composable
private fun PutAwayDialog(model: KitchenModel, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var lines by remember { mutableStateOf(listOf(ShopLine(), ShopLine(), ShopLine())) }
    var code by remember { mutableStateOf("") }
    var codeNote by remember { mutableStateOf<String?>(null) }
    val filled = lines.filter { it.name.isNotBlank() }
    val bad = filled.any { it.count.toDoubleOrNull()?.let { n -> n > 0 } != true }
    Dialog("Put away a shop", onClose) {
        P(attrs = { classes("small", "muted") }) {
            Text("What you bought, as you'd say it: 2 cans, 1 bag. Leave the place empty and it goes where that kind of food usually lives. Use-by dates are estimated, so there's no need to read them off.")
        }
        // A barcode typed off the pack: the household's own record of it first, then Open Food Facts.
        Div(attrs = { classes("row") }) {
            Input(InputType.Text, attrs = {
                classes("grow"); attr("aria-label", "Barcode"); attr("placeholder", "Barcode, typed from the pack"); attr("inputmode", "numeric"); value(code)
                onInput { code = it.value.filter(Char::isDigit) }
            })
            Button(attrs = {
                classes("btn", "outlined"); if (code.length !in 8..14 || model.busy) disabled()
                onClick {
                    scope.launch {
                        val found = model.lookupBarcode(code)
                        if (found == null) return@launch
                        val name = found.product?.let { listOfNotNull(it.brand, it.name).joinToString(" ") }
                        if (name == null) {
                            codeNote = found.note ?: "No product with that barcode. Type its name below."
                            return@launch
                        }
                        val line = ShopLine(name = name, barcode = found.barcode, foodId = found.foodId)
                        val at = lines.indexOfFirst { it.name.isBlank() }
                        lines = if (at < 0) lines + line + ShopLine() else lines.mapIndexed { i, x -> if (i == at) line else x }
                        codeNote = "Added ${name}" + (found.product?.quantityText?.let { " ($it)" } ?: "")
                        code = ""
                    }
                }
            }) { Text("Look up") }
        }
        codeNote?.let { P(attrs = { classes("small", "muted") }) { Text(it) } }
        lines.forEachIndexed { idx, l ->
            Div(attrs = { classes("ing-row") }) {
                Input(InputType.Text, attrs = { classes("qty"); attr("aria-label", "How many"); value(l.count); onInput { v -> lines = lines.mapIndexed { i, x -> if (i == idx) x.copy(count = v.value) else x } } })
                Select(attrs = { classes("compact"); attr("aria-label", "Unit"); onChange { v -> lines = lines.mapIndexed { i, x -> if (i == idx) x.copy(unit = MeasureUnit.entries.firstOrNull { it.name == v.value } ?: x.unit) else x } } }) {
                    MeasureUnit.entries.forEach { u -> Option(u.name, attrs = { if (l.unit == u) attr("selected", "") }) { Text(u.name.lowercase().replace('_', ' ')) } }
                }
                Input(InputType.Text, attrs = {
                    classes("grow"); attr("aria-label", "What"); attr("placeholder", "e.g. black beans"); value(l.name)
                    onInput { v -> lines = lines.mapIndexed { i, x -> if (i == idx) x.copy(name = v.value) else x }.let { if (idx == it.lastIndex && v.value.isNotBlank()) it + ShopLine() else it } }
                })
                Select(attrs = { classes("compact"); attr("aria-label", "Where"); onChange { v -> lines = lines.mapIndexed { i, x -> if (i == idx) x.copy(area = v.value ?: "") else x } } }) {
                    Option("", attrs = { if (l.area.isEmpty()) attr("selected", "") }) { Text("Usual place") }
                    model.areas.forEach { a -> Option(a.id, attrs = { if (l.area == a.id) attr("selected", "") }) { Text(a.name) } }
                }
            }
        }
        if (bad) P(attrs = { classes("error", "small") }) { Text("Each count is a number above 0.") }
        Button(attrs = {
            classes("btn"); if (filled.isEmpty() || bad || model.busy) disabled()
            onClick {
                val purchases = filled.map { l -> Purchase(l.name.trim(), foodId = l.foodId, quantity = Quantity(l.count.toDouble(), l.unit), areaId = l.area.ifEmpty { null }, barcode = l.barcode) }
                scope.launch { if (model.putAway(purchases)) onClose() }
            }
        }) { Text("Put away ${filled.size}") }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

@Composable
private fun AddAreaDialog(model: KitchenModel, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("freezer") }
    Dialog("Add a storage area", onClose) {
        Div(attrs = { classes("field") }) {
            Label { Text("Name") }
            Input(InputType.Text, attrs = { attr("placeholder", "e.g. Garage freezer"); value(name); onInput { name = it.value } })
        }
        Div(attrs = { classes("row") }) {
            listOf("fridge", "freezer", "pantry", "other").forEach { t ->
                Button(attrs = { classes("chip"); if (type == t) classes("on"); onClick { type = t } }) { Text(t.replaceFirstChar { it.uppercase() }) }
            }
        }
        P(attrs = { classes("small", "muted") }) { Text("The type decides use-by estimates and freezing, and can't change later.") }
        Button(attrs = { classes("btn"); if (name.isBlank() || model.busy) disabled(); onClick { scope.launch { if (model.addArea(name.trim(), type)) onClose() } } }) { Text("Add") }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}
