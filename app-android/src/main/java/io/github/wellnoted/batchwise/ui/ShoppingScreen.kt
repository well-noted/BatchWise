package io.github.wellnoted.batchwise.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.activity.compose.BackHandler
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.cart.CartHandoff
import io.github.wellnoted.batchwise.core.cart.CartLine
import io.github.wellnoted.batchwise.core.cart.CartPush
import io.github.wellnoted.batchwise.core.cart.CartPushes
import io.github.wellnoted.batchwise.core.cart.WalmartLinkCart
import io.github.wellnoted.batchwise.core.cart.CartRoute
import io.github.wellnoted.batchwise.core.cart.CartRouting
import io.github.wellnoted.batchwise.core.cart.KrogerApi
import io.github.wellnoted.batchwise.data.KrogerClient
import io.github.wellnoted.batchwise.data.KrogerSendStatus
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.data.Money
import io.github.wellnoted.batchwise.data.RangeList
import io.github.wellnoted.batchwise.data.Kitchen
import io.github.wellnoted.batchwise.core.inventory.Purchases
import io.github.wellnoted.batchwise.data.StoreInfo
import io.github.wellnoted.batchwise.data.Extras
import io.github.wellnoted.batchwise.data.Stores
import androidx.compose.material3.HorizontalDivider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** What the Walmart dialog shows after a send. */
private data class CartResult(
    val urls: List<String>,
    val opened: Int,
    val lines: List<CartLine>,
    val unmapped: List<String>,
    val alreadyOver: List<CartLine>,
    val notes: List<String>,
    val title: String = "Walmart cart",
    /** Kroger isn't connected: the dialog offers to connect. */
    val connect: Boolean = false,
)

/** Which recipes the list is narrowed to, per date range, while the app runs. Empty means every recipe. */
private object ShoppingSelection {
    private val byRange = mutableMapOf<String, Set<String>>()
    fun get(key: String): Set<String> = byRange[key].orEmpty()
    fun set(key: String, ids: Set<String>) { if (ids.isEmpty()) byRange.remove(key) else byRange[key] = ids }
}

/** The whole range's list, the one shown (narrowed to the selected recipes), and what's ticked. */
private class Built(val full: RangeList, val shown: RangeList, val checked: Set<String>, val putAway: Set<String>) {
    /** Ticked as bought and not put away yet: things that go in the kitchen, not staples kept at home or pantry checks. */
    fun toPutAway(): List<ListItem> = if (full.tripId != null) emptyList() else full.list.items.filter { it.key in checked && it.key !in putAway && !it.pantryCheck && it.storeId != Stores.HOME }
}

/**
 * The shopping list for a date range, in two stages: an overview of the planned recipes
 * (tap to choose which ones to shop for), then the ingredients grouped by aisle.
 * [onAddPrices] opens the assistant with the camera to read a store's receipt;
 * [onProposals] shows changes (such as those prices) waiting for approval;
 * [onReview] opens the ingredient matches, where recipes with weak links are fixed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppingScreen(onAddPrices: (storeName: String) -> Unit = {}, onProposals: () -> Unit = {}, onReview: () -> Unit = {}) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val thisMonday = Dates.monday(Dates.today())
    var fromText by rememberSaveable { mutableStateOf(thisMonday.toString()) }
    var toText by rememberSaveable { mutableStateOf(thisMonday.plusDays(6).toString()) }
    var listOpen by rememberSaveable { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var mapping by remember { mutableStateOf<ListItem?>(null) }
    var routing by remember { mutableStateOf<ListItem?>(null) }
    var aisle by remember { mutableStateOf<ListItem?>(null) }
    val pending by rememberQuery { io.github.wellnoted.batchwise.data.SyncClient.pendingCount(store) }
    var cart by remember { mutableStateOf<CartResult?>(null) }
    var menu by remember { mutableStateOf(false) }
    var cartMenu by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<String?>(null) }
    var units by remember { mutableStateOf(WeightUnits.GRAMS) }
    val fmt: (Quantity) -> String = { Measures.amount(it, units) }
    var puttingAway by remember { mutableStateOf<List<ListItem>?>(null) }
    val tripId by rememberQuery { store.myScope().tripId }
    val rangeKey = RangeList.listKey(fromText, toText, tripId)
    var selected by remember(rangeKey) { mutableStateOf(ShoppingSelection.get(rangeKey)) }
    fun select(ids: Set<String>) { selected = ids; ShoppingSelection.set(rangeKey, ids) }

    fun check(l: RangeList, i: ListItem, on: Boolean) = scope.launch {
        val undo = withContext(Dispatchers.IO) {
            c.store.setChecked(l.key, i.key, on)
            // A one-off hand-added item is done once bought; kept regulars stay.
            if (on) Extras.bought(c.store, i) else null
        }
        if (undo != null) UndoBus.offer("Bought ${i.name}", undo)
    }
    fun removeExtras(i: ListItem) = scope.launch {
        val undo = withContext(Dispatchers.IO) { Extras.remove(c.store, Extras.idsOf(i)) }
        UndoBus.offer("Removed ${i.name}", undo)
    }

    val built by rememberQuery(fromText, toText, selected) {
        val full = RangeList.build(store, catalog, fromText, toText)
        // A recipe taken off the plan drops out of the selection.
        val ids = selected.filter { id -> full.recipes.any { it.id == id } }.toSet()
        val shown = if (ids.isEmpty()) full else RangeList.build(store, catalog, fromText, toText, ids)
        units = WeightUnits.of(store)
        Built(full, shown, store.checkedItems(full.key), store.checkedItems(RangeList.putAwayKey(full.key)))
    }
    val from = LocalDate.parse(fromText)
    val to = LocalDate.parse(toText)

    fun share(markdown: Boolean) {
        val l = built?.shown ?: return
        val send = Intent(Intent.ACTION_SEND).setType(if (markdown) "text/markdown" else "text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Shopping list ${l.from} to ${l.to}")
            .putExtra(Intent.EXTRA_TEXT, l.asText(markdown, fmt))
        context.startActivity(Intent.createChooser(send, "Share shopping list"))
    }

    fun open(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            context.toast("No app can open Walmart links")
        }
    }

    /** Adds the Kroger part of the list through the server, which holds the Kroger sign-in. */
    fun sendToKroger() {
        val l = built?.shown ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val client = KrogerClient.configured(c.store)
                    ?: return@withContext CartResult(emptyList(), 0, emptyList(), emptyList(), emptyList(), listOf("Connect a BatchWise server first (Settings > Server sync). Kroger carts are filled through it."), "Kroger cart")
                val items = l.list.items.filter { CartRouting.routeFor(it.storeId, l.household) == CartRoute.KROGER_API }
                val r = client.send(items, l.key, c.store.cartPush("kroger", l.key), c.store::setCartPush)
                when (r.status) {
                    KrogerSendStatus.ADDED -> CartResult(emptyList(), 0, r.lines, r.unmapped, r.alreadyOver, listOf("Added to your Kroger cart.") + r.notes, "Kroger cart")
                    KrogerSendStatus.NOTHING_NEW -> CartResult(emptyList(), 0, emptyList(), r.unmapped, r.alreadyOver, r.notes, "Kroger cart")
                    KrogerSendStatus.NOT_CONNECTED -> CartResult(emptyList(), 0, r.lines, r.unmapped, r.alreadyOver, r.notes, "Kroger cart", connect = true)
                    KrogerSendStatus.ERROR -> CartResult(emptyList(), 0, emptyList(), r.unmapped, r.alreadyOver, listOf("Kroger didn't take the list: " + r.notes.joinToString()), "Kroger cart")
                }
            }
            cart = result
        }
    }

    fun connectKroger() {
        scope.launch {
            val url = withContext(Dispatchers.IO) { runCatching { KrogerClient.configured(c.store)?.authorizeUrl() } }
            url.onSuccess { u -> if (u != null) { cart = null; open(u) } else context.toast("Connect a BatchWise server first") }
                .onFailure { context.toast(it.message ?: "Couldn't start the Kroger sign-in") }
        }
    }

    fun sendToWalmart() {
        val l = built?.shown ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val provider = WalmartLinkCart()
                val items = l.list.items.filter { it.storeId == provider.id && !it.pantryCheck }
                val (wanted, unmapped) = provider.linesFor(items)
                val previous = c.store.cartPush(provider.id, l.key)
                val (toSend, alreadyOver) = CartPushes.delta(wanted, previous)
                when (val h = provider.handoff(toSend, unmapped)) {
                    is CartHandoff.OpenUrls -> {
                        val now = Instant.now().toString()
                        c.store.setCartPush((previous ?: CartPush(provider.id, l.key, now, emptyMap())).plus(h.lines, now))
                        CartResult(h.urls, 0, h.lines, h.unmapped, alreadyOver, h.notes)
                    }
                    is CartHandoff.Unsupported -> CartResult(emptyList(), 0, emptyList(), unmapped, alreadyOver, listOf(h.reason))
                }
            }
            cart = result
            result.urls.firstOrNull()?.let { open(it); cart = result.copy(opened = 1) }
        }
    }

    BackHandler(enabled = listOpen) { listOpen = false }

    if (!listOpen) {
        ScreenScaffold("Shopping list", inbox = true) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { fromText = from.minusWeeks(1).toString(); toText = to.minusWeeks(1).toString() }) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous week")
                    }
                    Text(Dates.range(from, to), Modifier.weight(1f).clickable { picking = true }.padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                    if (from != thisMonday || to != thisMonday.plusDays(6)) {
                        TextButton(onClick = { fromText = thisMonday.toString(); toText = thisMonday.plusDays(6).toString() }) { Text("This week") }
                    }
                    IconButton(onClick = { fromText = from.plusWeeks(1).toString(); toText = to.plusWeeks(1).toString() }) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next week")
                    }
                }
                val b = built ?: return@Column Loading()
                val full = b.full
                AddItemRow { adding = it }
                if (full.entryCount == 0 && full.list.items.isEmpty() && full.fromHome.isEmpty()) {
                    return@Column EmptyState("Nothing planned", "Add recipes to the week and their ingredients show up here. Add anything else above.")
                }
                val narrowed = b.shown.selected
                LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
                    if ((pending ?: 0) > 0) item {
                        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clickable(onClick = onProposals),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${pending} change${if (pending == 1) "" else "s"} waiting for approval, such as prices from receipts.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = onProposals) { Text("Review") }
                            }
                        }
                    }
                    item {
                        Card(
                            Modifier.fillMaxWidth().padding(12.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        ) {
                            Column {
                                OverviewRow(
                                    { OverviewIcon(Icons.Outlined.ShoppingCart) }, "View all ingredients", "${full.list.items.size}", narrowed == null,
                                ) { select(emptySet()); listOpen = true }
                                full.recipes.forEach { r ->
                                    HorizontalDivider(Modifier.padding(start = 72.dp))
                                    OverviewRow({ RecipeThumb(r.imagePath, 48) }, r.title, null, narrowed?.contains(r.id) == true) {
                                        select(RangeList.toggle(narrowed.orEmpty(), r.id))
                                    }
                                }
                                if (full.extrasCount > 0) {
                                    HorizontalDivider(Modifier.padding(start = 72.dp))
                                    OverviewRow({ OverviewIcon(Icons.Outlined.Add) }, "Added items · ${full.extrasCount}", null, false) { listOpen = true }
                                }
                            }
                        }
                    }
                    if (narrowed != null) item {
                        val n = narrowed.size
                        Card(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp).clickable { listOpen = true },
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        ) {
                            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Shop for $n recipe${if (n == 1) "" else "s"}", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "${b.shown.list.items.size} items" + if (full.extrasCount > 0) ", with your added items" else "",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Open the list")
                            }
                        }
                    }
                    if (full.recipes.size > 1) item {
                        Text(
                            if (narrowed == null) "Tap recipes to shop for only some of them." else "Tap recipes to add or remove them. View all ingredients shops for everything.",
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    planNote(full)?.let { note -> item { QuietNote(note, onReview.takeIf { full.needsLinks.isNotEmpty() }) } }
                }
            }
        }
    } else {
        val b = built
        val l = b?.shown
        val title = when (val ids = l?.selected) {
            null -> "All ingredients"
            else -> if (ids.size == 1) b.full.recipes.firstOrNull { it.id in ids }?.title ?: "1 recipe" else "${ids.size} recipes"
        }
        ScreenScaffold(
            title, onBack = { listOpen = false },
            actions = {
                // One cart button per store on this list that has a cart: a single store goes straight to its cart,
                // several open a menu. Stores without a cart provider (or turned off) show none.
                val carts = l?.let { CartRouting.cartStores(it.list.items, it.household) }.orEmpty()
                if (carts.isNotEmpty()) {
                    IconButton(onClick = {
                        if (carts.size == 1) { if (carts.single().second == CartRoute.KROGER_API) sendToKroger() else sendToWalmart() } else cartMenu = true
                    }) {
                        Icon(Icons.Outlined.ShoppingCart, if (carts.size == 1) "Add to ${carts.single().first.name} cart" else "Add to a cart")
                    }
                    DropdownMenu(cartMenu, { cartMenu = false }) {
                        carts.forEach { (st, route) ->
                            DropdownMenuItem(
                                text = { Text("Add to ${st.name} cart") },
                                leadingIcon = { Icon(Icons.Outlined.ShoppingCart, null) },
                                onClick = { cartMenu = false; if (route == CartRoute.KROGER_API) sendToKroger() else sendToWalmart() },
                            )
                        }
                    }
                }
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Share as text") }, leadingIcon = { Icon(Icons.Outlined.Share, null) }, onClick = { menu = false; share(false) })
                    DropdownMenuItem(text = { Text("Share as Markdown") }, leadingIcon = { Icon(Icons.Outlined.Share, null) }, onClick = { menu = false; share(true) })
                    DropdownMenuItem(text = { Text("Reset what was sent to ${if (l?.let { CartRouting.isOn(it.household, "kroger") } == true) "carts" else "Walmart"}…") }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) }, onClick = { menu = false; confirmReset = true })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Dates: ${Dates.range(from, to)}") }, leadingIcon = { Icon(Icons.Outlined.DateRange, null) }, onClick = { menu = false; picking = true })
                }
            },
        ) { pad ->
            if (b == null || l == null) return@ScreenScaffold Loading(Modifier.padding(pad))
            val checked = b.checked
            LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
                item { AddItemRow { adding = it } }
                val away = b.toPutAway()
                if (away.isNotEmpty()) item(key = "put-away") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${away.size} bought", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        androidx.compose.material3.FilledTonalButton(onClick = { puttingAway = away }) { Text("Put away") }
                    }
                }
                l.selected?.let { ids ->
                    item {
                        Text(
                            "Only what " + b.full.recipes.filter { it.id in ids }.joinToString { it.title } + " need" + if (l.extrasCount > 0) ", plus your added items." else ".",
                            Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                l.grouped().forEach { (store, sections) ->
                    item(key = "$store/header") {
                        val (cents, priced, count) = l.storeTotal(store)
                        val stale = l.staleCount(store)
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(store.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                if (priced > 0) "  · about ${Money.format(cents)}" + (if (priced < count) " ($priced of $count priced)" else "") +
                                    (if (stale > 0) " · $stale over ${io.github.wellnoted.batchwise.data.Prices.STALE_DAYS} days old" else "") else "",
                                Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "Add prices", Modifier.clickable { onAddPrices(store) }.padding(8.dp),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    // Each aisle is one rounded card, so a store's list reads as a few blocks rather than one long column.
                    sections.forEach { (section, items) ->
                        item(key = "$store/aisle/$section") {
                            AisleCard(section) {
                                items.forEach { i ->
                                    ItemRow(
                                        i, i.needed?.let { fmt(RangeList.buyable(it)) }.orEmpty(), l.pack(i), i.key in checked, l.storeName(i.storeId),
                                        onCheck = { on -> check(l, i, on) },
                                        onMap = { mapping = i }, onRoute = { routing = i }, onRemove = { removeExtras(i) }, onAisle = { aisle = i },
                                    )
                                }
                            }
                        }
                    }
                }
                if (l.fromHome.isNotEmpty()) item(key = "home") {
                    AisleCard("From home", "Grown or always stocked, so not bought.") {
                        l.fromHome.forEach { i ->
                            ItemRow(
                                i, "", i.product?.name?.let { "use $it" }, i.key in checked, Stores.HOME_NAME,
                                onCheck = { on -> check(l, i, on) },
                                onMap = null, onRoute = { routing = i },
                            )
                        }
                    }
                }
                if (l.pantry.isNotEmpty()) item(key = "pantry") {
                    AisleCard("Check you have") {
                        l.pantry.forEach { i ->
                            ItemRow(i, "", null, i.key in checked, l.storeName(i.storeId), onCheck = { on -> check(l, i, on) }, onMap = null, onRoute = null)
                        }
                    }
                }
                if (l.list.coveredByInventory.isNotEmpty()) item {
                    Text("Already in the kitchen: " + l.list.coveredByInventory.joinToString(), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                }
                planNote(b.full)?.let { note -> item { QuietNote(note, onReview.takeIf { b.full.needsLinks.isNotEmpty() }) } }
            }
        }
    }

    puttingAway?.let { items ->
        PutAwayDialog(items, fmt, onDismiss = { puttingAway = null }) { chosen ->
            puttingAway = null
            val listKey = built?.full?.key ?: return@PutAwayDialog
            scope.launch {
                val id = withContext(Dispatchers.IO) {
                    // Everything offered counts as dealt with, put away or not, so it isn't offered again.
                    items.forEach { c.store.setChecked(RangeList.putAwayKey(listKey), it.key, true) }
                    if (chosen.isEmpty()) null
                    else c.store.commit("Put away ${chosen.size} things", Kitchen.putAwayChanges(c.store, c.catalog, chosen, Dates.today().toString()))
                }
                if (id != null) UndoBus.offer("Put away ${chosen.size} thing${if (chosen.size == 1) "" else "s"}", id)
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset what was sent to Walmart?") },
            text = {
                Text(
                    "BatchWise remembers what it already put in your Walmart cart for ${Dates.range(from, to)}, so sending again only adds what's new. " +
                        "Reset if you emptied the cart or changed it in the Walmart app: the next send adds everything on the list again.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    val key = rangeKey
                    scope.launch(Dispatchers.IO) { listOf("walmart", "kroger").forEach { c.store.resetCartPush(it, key) } }
                    context.toast("Sent items reset. The next send adds everything again.")
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }

    if (picking) {
        val state = rememberDateRangePickerState(
            initialSelectedStartDateMillis = from.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
            initialSelectedEndDateMillis = to.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(enabled = state.selectedStartDateMillis != null, onClick = {
                    val s = Instant.ofEpochMilli(state.selectedStartDateMillis!!).atZone(ZoneOffset.UTC).toLocalDate()
                    val e = state.selectedEndDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() } ?: s
                    fromText = s.toString(); toText = e.toString(); picking = false
                }) { Text("Use these dates") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DateRangePicker(state, Modifier.weight(1f)) }
    }

    val listNow = built?.shown
    mapping?.let { item ->
        val storeName = listNow?.storeName(item.storeId) ?: item.storeId
        MapProductDialog(item, storeName, onDismiss = { mapping = null }) { product ->
            mapping = null
            scope.launch {
                val id = withContext(Dispatchers.IO) { c.store.commit("Map ${item.name} to ${product.name} at $storeName", listOf(Change.UpsertProduct(product))) }
                UndoBus.offer("Mapped ${item.name} at $storeName", id)
            }
        }
    }

    routing?.let { item ->
        val default = listNow?.household?.routing?.defaultStoreId ?: "walmart"
        BuyAtDialog(
            item, listNow?.stores.orEmpty(), default, onDismiss = { routing = null },
            onHome = { note ->
                routing = null
                scope.launch {
                    val id = withContext(Dispatchers.IO) {
                        if (note == null) c.store.commit("Buy ${item.name} again", listOf(Change.DeleteProduct(item.foodId!!, Stores.HOME)))
                        else c.store.commit("Have ${item.name} at home: $note", listOf(Change.UpsertProduct(Product(item.foodId!!, Stores.HOME, note, Quantity(1.0, MeasureUnit.ITEM)))))
                    }
                    UndoBus.offer(if (note == null) "${item.name} is back on the list" else "${item.name} comes from home", id)
                }
            },
        ) { storeId, newName ->
            routing = null
            scope.launch {
                val id = withContext(Dispatchers.IO) {
                    val target = newName?.let { Stores.add(c.store, it) } ?: storeId ?: default
                    val label = newName ?: listNow?.storeName(target) ?: target
                    c.store.commit("Buy ${item.name} at $label", listOf(Change.RouteFood(item.foodId!!, target.takeIf { it != default })))
                }
                UndoBus.offer("Moved ${item.name}", id)
            }
        }
    }

    aisle?.let { item ->
        AisleDialog(item, listNow?.aisles() ?: RangeList.AISLES, onDismiss = { aisle = null }) { section ->
            aisle = null
            scope.launch {
                val r = withContext(Dispatchers.IO) {
                    runCatching {
                        // Same id: a household copy of a USDA food wins everywhere, so this fixes every list, not just this one.
                        val food = c.catalog.food(item.foodId!!) ?: error("no food ${item.foodId}")
                        c.store.commit("Move ${food.name} to $section", listOf(Change.UpsertFood(food.copy(storeSection = section))))
                    }
                }
                r.onSuccess { UndoBus.offer("Moved ${item.name} to $section", it) }.onFailure { context.toast(it.message ?: "Couldn't move it") }
            }
        }
    }

    adding?.let { name ->
        AddItemDialog(name, storesForExtras(listNow?.stores.orEmpty()), units, onDismiss = { adding = null }) { item ->
            adding = null
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { Extras.add(c.store, c.catalog, listOf(item)) } }
                r.onSuccess { (added, undo) -> UndoBus.offer("Added ${added.first().name}" + if (added.first().foodId != null) " (merged with recipe needs)" else "", undo) }
                    .onFailure { context.toast(it.message ?: "Couldn't add it") }
            }
        }
    }

    cart?.let { r ->
        AlertDialog(
            onDismissRequest = { cart = null },
            title = { Text(r.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (r.lines.isNotEmpty()) {
                        Text(if (r.title == "Walmart cart") "Sending:" else if (r.connect) "Waiting to be added:" else "Added:", fontWeight = FontWeight.SemiBold)
                        r.lines.forEach { Text("• ${it.quantity} × ${it.name}" + if (it.uncertain != null) " (check the amount: ${it.uncertain})" else "") }
                    }
                    if (r.urls.size > 1) Text("Walmart takes ${r.urls.size} links for this list. Opened ${r.opened} of ${r.urls.size}.")
                    if (r.unmapped.isNotEmpty()) Text("Not mapped to a ${r.title.removeSuffix(" cart")} product: " + r.unmapped.joinToString(), style = MaterialTheme.typography.bodySmall)
                    if (r.alreadyOver.isNotEmpty()) {
                        Text("Already sent more than this list needs now (a cart can't be reduced from here, so check it): " +
                            r.alreadyOver.joinToString { "${it.quantity} × ${it.name}" }, style = MaterialTheme.typography.bodySmall)
                    }
                    r.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            },
            confirmButton = {
                if (r.opened < r.urls.size) {
                    TextButton(onClick = { open(r.urls[r.opened]); cart = r.copy(opened = r.opened + 1) }) { Text("Open link ${r.opened + 1} of ${r.urls.size}") }
                } else if (r.connect) {
                    TextButton(onClick = ::connectKroger) { Text("Connect Kroger") }
                } else TextButton(onClick = { cart = null }) { Text("Done") }
            },
            dismissButton = if (r.connect) ({ TextButton(onClick = { cart = null }) { Text("Not now") } }) else null,
        )
    }
}

/** The one quiet line about the plan: recipes whose ingredient links need checking, and anything else wrong with it. */
private fun planNote(l: RangeList): String? {
    val n = l.needsLinks.size
    val parts = listOfNotNull(
        if (n > 0) "$n recipe${if (n == 1) " needs" else "s need"} ingredient links" else null,
        l.planProblems.takeIf { it.isNotEmpty() }?.joinToString(" "),
    )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun QuietNote(text: String, onReview: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().then(if (onReview != null) Modifier.clickable(onClick = onReview) else Modifier).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onReview != null) Text(" · Review", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun OverviewIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    androidx.compose.material3.Surface(Modifier.size(48.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
    }
}

/** A row on the overview: a picture, a title, a count and a chevron. [selected] highlights a recipe that's included. */
@Composable
private fun OverviewRow(leading: @Composable () -> Unit, title: String, count: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        leading()
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2,
            fontWeight = if (selected) FontWeight.SemiBold else null)
        count?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (selected) Icon(androidx.compose.material.icons.Icons.Filled.CheckCircle, "Included", tint = MaterialTheme.colorScheme.primary)
        else Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One aisle (or From home, Check you have) as a rounded card. */
@Composable
private fun AisleCard(title: String, note: String? = null, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(title, Modifier.padding(start = 16.dp, top = 4.dp, bottom = if (note == null) 2.dp else 0.dp), style = MaterialTheme.typography.titleMedium)
            note?.let { Text(it, Modifier.padding(start = 16.dp, bottom = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            content()
        }
    }
}

/** A tick circle and "amount name", with the product to buy and any notes underneath. */
@Composable
private fun ItemRow(
    i: ListItem, need: String, detail: String?, checked: Boolean, storeName: String, onCheck: (Boolean) -> Unit, onMap: (() -> Unit)?, onRoute: (() -> Unit)?,
    onRemove: (() -> Unit)? = null, onAisle: (() -> Unit)? = null,
) {
    val handAdded = Extras.idsOf(i).isNotEmpty()
    var menu by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().clickable { onCheck(!checked) }.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // A round tick, as in the recipe's ingredient list.
        IconButton(onClick = { onCheck(!checked) }) {
            Icon(
                if (checked) androidx.compose.material.icons.Icons.Filled.CheckCircle else androidx.compose.material.icons.Icons.Outlined.RadioButtonUnchecked,
                if (checked) "Got it" else "Not yet",
                tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            )
        }
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    if (need.isNotEmpty()) {
                        pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold))
                        append(need); append(" ")
                        pop()
                    }
                    append(i.name)
                },
                textDecoration = if (checked) TextDecoration.LineThrough else null, style = MaterialTheme.typography.bodyLarge,
                color = if (checked) muted else MaterialTheme.colorScheme.onSurface,
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
            // What's in the kitchen that didn't cover it: "1 opened at home", "running low at home".
            i.atHome.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
            i.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
        }
        if (((onMap != null || onRoute != null) && i.foodId != null) || (onRemove != null && handAdded)) {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More", tint = muted) }
            DropdownMenu(menu, { menu = false }) {
                if (onMap != null && i.foodId != null) DropdownMenuItem(text = { Text(if (i.product == null) "Map $storeName product" else "Change $storeName product") }, onClick = { menu = false; onMap() })
                if (onRoute != null && i.foodId != null) DropdownMenuItem(text = { Text("Buy at another store…") }, onClick = { menu = false; onRoute() })
                if (onAisle != null && i.foodId != null) DropdownMenuItem(text = { Text("Move to aisle…") }, onClick = { menu = false; onAisle() })
                if (onRemove != null && handAdded) DropdownMenuItem(text = { Text("Remove from the list") }, onClick = { menu = false; onRemove() })
            }
        }
    }
}

/**
 * Map a list item's food to a product at the store it's bought at. Walmart
 * takes a product link (for cart links); other stores just need a name and a
 * package size, with an optional SKU or note.
 */
@Composable
internal fun MapProductDialog(item: ListItem, storeName: String, onDismiss: () -> Unit, onSave: (Product) -> Unit) {
    val walmart = item.storeId == "walmart"
    val kroger = item.storeId == "kroger"
    var link by remember { mutableStateOf(item.product?.sku ?: "") }
    var name by remember { mutableStateOf(item.product?.name ?: item.name) }
    var amount by remember { mutableStateOf(item.product?.packageQuantity?.amount?.let { io.github.wellnoted.batchwise.core.scaling.AmountFormat.decimal(it) } ?: "") }
    var price by remember { mutableStateOf(item.product?.priceCents?.let { Money.format(it).removePrefix("$") } ?: "") }
    var unit by remember { mutableStateOf(item.product?.packageQuantity?.unit ?: item.needed?.unit ?: MeasureUnit.OZ) }
    var unitMenu by remember { mutableStateOf(false) }
    val sku = if (walmart) WalmartLinkCart.itemIdFrom(link) else if (kroger) KrogerApi.upcFrom(link) else link.trim().ifEmpty { null }
    val qty = amount.toDoubleOrNull()?.takeIf { it > 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Map $storeName product") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("For: ${item.name}", style = MaterialTheme.typography.bodySmall)
                if (walmart) {
                    OutlinedTextField(link, { link = it }, label = { Text("Walmart product link or item id") }, singleLine = true,
                        supportingText = { Text(if (link.isBlank()) "Share the product from the Walmart app and paste the link." else if (sku == null) "No item id found in that link" else "Item $sku") },
                        isError = link.isNotBlank() && sku == null, modifier = Modifier.fillMaxWidth())
                } else if (kroger) {
                    OutlinedTextField(link, { link = it }, label = { Text("Kroger UPC or product link") }, singleLine = true,
                        supportingText = { Text(if (link.isBlank()) "The 13-digit UPC, or a kroger.com product link." else if (sku == null) "No UPC found in that" else "UPC $sku") },
                        isError = link.isNotBlank() && sku == null, modifier = Modifier.fillMaxWidth())
                } else {
                    OutlinedTextField(link, { link = it }, label = { Text("SKU, aisle or note (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(name, { name = it }, label = { Text("Product name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(amount, { amount = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Package size") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                    Column {
                        OutlinedButton(onClick = { unitMenu = true }) { Text(unit.symbol) }
                        DropdownMenu(unitMenu, { unitMenu = false }) {
                            MeasureUnit.entries.filter { it.dimension != Dimension.COUNT || it == MeasureUnit.ITEM || it == MeasureUnit.CAN }.forEach { u ->
                                DropdownMenuItem(text = { Text(u.symbol) }, onClick = { unit = u; unitMenu = false })
                            }
                        }
                    }
                }
                OutlinedTextField(price, { price = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Price per package (optional)") }, singleLine = true,
                    prefix = { Text("$") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = (sku != null || !(walmart || kroger)) && qty != null && item.foodId != null && name.isNotBlank(), onClick = {
                val cents = Money.parse(price)
                // A price typed here is dated today; an unchanged one keeps where it came from.
                val same = cents == item.product?.priceCents
                onSave(Product(
                    item.foodId!!, item.storeId, name.trim(), Quantity(qty!!, unit), sku = sku, priceCents = cents,
                    priceSeen = if (same) item.product?.priceSeen else cents?.let { LocalDate.now().toString() },
                    priceSource = if (same) item.product?.priceSource else cents?.let { "manual" },
                ))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Choose the aisle a food is filed under. It changes the food, so every list uses it from now on. */
@Composable
private fun AisleDialog(item: ListItem, aisles: List<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var other by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move ${item.name} to") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                aisles.forEach { a ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(a) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(a, Modifier.weight(1f), fontWeight = if (a == item.section) FontWeight.SemiBold else null)
                        if (a == item.section) Text("current", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                OutlinedTextField(other, { other = it }, label = { Text("Another aisle") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Every list files ${item.name} here from now on.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(enabled = other.isNotBlank(), onClick = { onPick(other.trim()) }) { Text("Use") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Choose which store an item is bought at, or add a new store. Remembered for this food from now on. */
@Composable
internal fun BuyAtDialog(
    item: ListItem, stores: List<StoreInfo>, defaultStoreId: String, onDismiss: () -> Unit,
    /** A note means "we have this at home, use <note>"; null means buy it again. */
    onHome: (note: String?) -> Unit,
    onPick: (storeId: String?, newName: String?) -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    val atHome = item.storeId == Stores.HOME
    var homeNote by remember { mutableStateOf(if (atHome) item.product?.name.orEmpty() else "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Buy ${item.name} at") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                stores.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(s.id, null) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            s.name + if (s.id == defaultStoreId) " (default)" else "", Modifier.weight(1f),
                            fontWeight = if (s.id == item.storeId) FontWeight.SemiBold else null,
                        )
                        if (s.id == item.storeId) Text("current", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                OutlinedTextField(newName, { newName = it }, label = { Text("New store, e.g. H Mart") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Or don't buy it", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    homeNote, { homeNote = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("What we use from home") }, placeholder = { Text("e.g. Cuban oregano from the garden") },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = homeNote.isNotBlank(), onClick = { onHome(homeNote.trim()) }) { Text(if (atHome) "Update" else "We have this at home") }
                    if (atHome) TextButton(onClick = { onHome(null) }) { Text("Buy it again") }
                }
                Text(
                    "Every list will put ${item.name} under this store. Map a product there for its package size.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(enabled = newName.isNotBlank(), onClick = { onPick(null, newName.trim()) }) { Text("Add store") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** After shopping: what was bought goes into the kitchen, each where it usually goes. Tapping a line leaves out what isn't food or isn't staying. */
@Composable
private fun PutAwayDialog(items: List<ListItem>, fmt: (Quantity) -> String, onDismiss: () -> Unit, onPut: (List<ListItem>) -> Unit) {
    var keep by remember(items) { mutableStateOf(items.map { it.key }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Put away") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("These go in the kitchen, in the fridge, freezer or pantry as usual. Tap anything that isn't staying to leave it out.", style = MaterialTheme.typography.bodySmall)
                items.forEach { i ->
                    val on = i.key in keep
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp).pickable(on) { keep = if (on) keep - i.key else keep + i.key }.padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // What the list asked for reads better than "1" of a pack.
                        Text(listOfNotNull((i.needed ?: Purchases.fromListItem(i).quantity)?.let { fmt(RangeList.buyable(it)) }, i.name).joinToString(" "), Modifier.weight(1f))
                        PickedTick(on)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPut(items.filter { it.key in keep }) }) { Text("Put away") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}
