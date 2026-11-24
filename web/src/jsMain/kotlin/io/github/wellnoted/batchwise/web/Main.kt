package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.people.Avatars
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Main
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.events.KeyboardEvent

fun main() {
    val api = BatchWiseApi(FetchTransport())
    val session = SessionModel(api, deviceName(window.navigator.userAgent))
    val router = Router()
    // Compose adds to the root; take the "Loading" placeholder out first.
    document.getElementById("root")?.textContent = ""
    renderComposable(rootElementId = "root") {
        LaunchedEffect(Unit) { session.load() }
        when (val s = session.session) {
            Session.Loading -> P(attrs = { classes("boot") }) { Text("Loading BatchWise…") }
            is Session.SignedOut -> SignInScreen(session, s.message)
            is Session.SignedIn -> Shell(api, session, s.me, router)
        }
    }
}

// ---- Navigation ----

/** The rail's places, named and ordered like the phone's bottom bar, then the rest. */
enum class Place(val path: String, val label: String, val icon: String, val primary: Boolean = true) {
    Home("", "Home", "i-home"),
    Day("day", "Day", "i-day"),
    Week("week", "Week", "i-week"),
    Recipes("recipes", "Recipes", "i-recipes"),
    Shopping("shopping", "Shopping", "i-shopping"),
    Kitchen("kitchen", "Kitchen", "i-kitchen"),
    Inbox("inbox", "Inbox", "i-inbox", primary = false),
    Proposals("proposals", "Proposals", "i-proposals", primary = false),
    History("history", "History", "i-history", primary = false),
    Assistant("assistant", "Assistant", "i-chat", primary = false),
    Settings("settings", "Settings", "i-settings", primary = false),
    ;

    val href get() = "/app/$path"
}

/** The place in the address bar, kept in step with the browser's back and forward buttons. */
class Router {
    var place: Place by mutableStateOf(current().first)
        private set

    /** What's open inside the place, e.g. the recipe id in `/app/recipes/<id>`. */
    var sub: String? by mutableStateOf(current().second)
        private set

    init {
        window.addEventListener("popstate", { current().let { (p, s) -> place = p; sub = s } })
    }

    fun go(p: Place, inside: String? = null) {
        if (p == place && inside == sub) return
        window.history.pushState(null, "", p.href + (inside?.let { "/" + BatchWiseApi.enc(it) } ?: ""))
        place = p
        sub = inside
        document.title = if (p == Place.Home) "BatchWise" else "${p.label} · BatchWise"
    }

    private fun current(): Pair<Place, String?> {
        val parts = window.location.pathname.removePrefix("/app").trim('/').split('/')
        val place = Place.entries.firstOrNull { it.path == parts.first() } ?: Place.Home
        return place to parts.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { decodeURIComponent(it) }
    }
}

private external fun decodeURIComponent(s: String): String

/** This browser's IANA time zone, e.g. "America/Phoenix". */
fun browserZone(): String? = js("Intl.DateTimeFormat().resolvedOptions().timeZone") as? String

@Composable
fun Icon(name: String) = Span(attrs = { classes("icon", name); attr("aria-hidden", "true") })

@Composable
private fun Shell(api: BatchWiseApi, session: SessionModel, me: WebMe, router: Router) {
    val scope = rememberCoroutineScope()
    // Someone whose travel mode is on sees their trip's plan, list and people; everyone else, the household's.
    val overview = remember { OverviewModel(api, tripFor = { h -> me.tripIn(h) }) }
    val plan = remember { PlanModel(api, me.today, trip = { overview.household?.let(me::tripIn) }) }
    val calendar = remember { CalendarModel(api) }
    val kitchen = remember { KitchenModel(api) }
    val shopping = remember { ShoppingModel(api, me.today, trip = { overview.household?.let(me::tripIn) }) }
    val inbox = remember { InboxModel(api) }
    val proposals = remember { ProposalsModel(api) }
    val history = remember { HistoryModel(api) }
    val settings = remember { SettingsModel(api) }
    val products = remember { ProductsModel(api) }
    val water = remember { WaterModel(api) }
    val assistant = remember { AssistantModel(api, today = { me.today }, zone = { overview.household?.timeZone ?: browserZone() }) }
    var pending by remember { mutableStateOf(0) }

    // Live updates: when a phone or an assistant changes something, reload what's on screen.
    LaunchedEffect(me.deviceId) {
        try {
            overview.load(me.today)
            pending = overview.overview?.pendingProposals ?: 0
            inbox.load()
            LiveUpdates(api, me.lastSeq, pending).run(visible = { document.asDynamic().visibilityState == "visible" }) { head ->
                pending = head.pendingProposals
                overview.load(me.today)
                inbox.load()
                if (router.place == Place.Proposals && proposals.proposals != null) proposals.load()
                if (router.place == Place.History && history.events != null) history.load()
                if (router.place == Place.Settings && settings.household != null && head.keys.any { it.startsWith("household") || it.startsWith("person") || it.startsWith("store") }) settings.load()
                if (router.place == Place.Day && water.date != null) water.date?.let { d -> water.load(d, overview.household?.shownTo(me)?.members()?.map { it.id }.orEmpty()) }
                if (plan.week != null && plan.touchedBy(head.keys, head.truncated)) plan.load()
                if (router.place == Place.Shopping && shopping.list != null) shopping.load()
                if (router.place == Place.Kitchen && (head.truncated || head.keys.any { it.startsWith("inventory") || it.startsWith("item") })) kitchen.load()
            }
        } catch (e: ApiException) {
            if (e.status == 401) session.revoked()
        }
    }

    Div(attrs = { classes("shell") }) {
        Nav(attrs = { classes("rail"); attr("aria-label", "BatchWise") }) {
            Place.entries.forEach { p ->
                if (p == Place.Settings) Div(attrs = { classes("spacer") })
                A(href = p.href, attrs = {
                    classes("rail-item")
                    if (!p.primary) classes("secondary")
                    if (router.place == p) attr("aria-current", "page")
                    onClick { e -> e.preventDefault(); router.go(p) }
                }) {
                    Span(attrs = { classes("pill") }) {
                        Icon(p.icon)
                        val count = when (p) {
                            Place.Proposals -> pending
                            Place.Inbox -> inbox.unread
                            else -> 0
                        }
                        if (count > 0) Span(attrs = { classes("badge") }) { Text(count.toString()) }
                    }
                    Text(p.label)
                }
            }
            Button(attrs = {
                classes("rail-item", "secondary")
                onClick { scope.launch { session.signOut() } }
                attr("title", "Sign out and revoke this browser")
            }) {
                Span(attrs = { classes("pill") }) { Icon("i-logout") }
                Text("Sign out")
            }
        }
        Main(attrs = { classes("content") }) {
            // The plan screens and recipe flags read people from this: the household at home, or the traveller's party.
            val household = overview.household?.shownTo(me)
            when {
                router.place == Place.Home -> HomeScreen(api, me, overview, router)
                (router.place == Place.Day || router.place == Place.Week) && household != null ->
                    PlanScreen(plan, calendar, household, me, dayFirst = router.place == Place.Day, water = water)
                router.place == Place.Recipes && household != null -> RecipesScreen(api, router, household, me)
                router.place == Place.Kitchen -> KitchenScreen(kitchen, router)
                router.place == Place.Shopping && household != null -> ShoppingScreen(shopping, household)
                router.place == Place.Inbox -> InboxScreen(inbox, router)
                router.place == Place.Proposals -> ProposalsScreen(proposals, router)
                router.place == Place.History -> HistoryScreen(history)
                router.place == Place.Assistant -> AssistantScreen(assistant)
                router.place == Place.Settings -> SettingsScreen(settings, products, router, me)
                // These need the household, which arrives a moment after sign-in.
                else -> P(attrs = { classes("muted") }) { Text("Loading…") }
            }
        }
    }
}

// ---- Home: the household at a glance ----

@Composable
private fun HomeScreen(api: BatchWiseApi, me: WebMe, model: OverviewModel, router: Router) {
    val o = model.overview
    Div(attrs = { classes("page-head") }) {
        Div(attrs = { classes("grow") }) {
            H1 { Text(me.serverName) }
            P(attrs = { classes("muted") }) {
                Text(if (me.personName != null) "Signed in as ${me.personName} on ${me.deviceName}" else "Signed in for the household on ${me.deviceName}")
            }
        }
    }
    model.error?.let { Div(attrs = { classes("banner", "error") }) { Text(it) } }
    if (o == null) {
        P(attrs = { classes("muted") }) { Text("Loading…") }
        return
    }
    o.warnings.forEach { Div(attrs = { classes("banner") }) { Text(it) } }
    Div(attrs = { classes("grid") }) {
        Div(attrs = { classes("card") }) {
            H3 { Text("Today") }
            P(attrs = { classes("muted", "small") }) { Text(me.today) }
            if (o.meals.isEmpty()) {
                P(attrs = { classes("muted") }) { Text("Nothing planned.") }
            } else {
                Ul(attrs = { classes("list") }) {
                    o.meals.forEach { m ->
                        Li {
                            Span(attrs = { classes("occasion") }) { Text(m.occasion) }
                            Div {
                                P { Text(m.title + if (m.cooked) " · cooked" else "") }
                                P(attrs = { classes("muted", "small") }) { Text(m.people.joinToString()) }
                            }
                        }
                    }
                }
            }
        }
        val trip = me.tripIn(o.household)?.let { Trips.trip(o.household, it) }
        Div(attrs = { classes("card") }) {
            H3 { Text(if (trip != null) "Your trip" else "Household") }
            Ul(attrs = { classes("list") }) {
                o.household.shownTo(me).members().forEach { p ->
                    Li {
                        Span(attrs = { classes("avatar"); attr("aria-hidden", "true") }) { Text(Avatars.of(o.household, p.id)) }
                        Text(p.name)
                        if (p.id == me.personId) Span(attrs = { classes("chip", "on") }) { Text("You") }
                        if (p.kind.name != "MEMBER") Span(attrs = { classes("chip") }) { Text("Guest") }
                    }
                }
            }
            if (trip == null) {
                // Who is away from the household, so nobody wonders where they are.
                val away = Trips.trips(o.household)
                if (away.isNotEmpty()) P(attrs = { classes("muted", "small") }) {
                    Text("Away: " + away.joinToString("; ") { Trips.label(it) })
                }
            } else {
                P(attrs = { classes("muted", "small") }) { Text("Plan, shopping and cooking here are for your trip. The household's carry on without you.") }
            }
            if (me.personId != null) Div(attrs = { classes("row") }) {
                Button(attrs = { classes("btn", "text"); onClick { router.go(Place.Settings, "people") } }) { Text(if (trip != null) "Trip settings" else "Travel mode") }
            }
        }
        Div(attrs = { classes("card", "filled") }) {
            H3 { Text("Recipes") }
            P(attrs = { classes("stat") }) { Text(o.recipes.toString()) }
        }
        Div(attrs = { classes("card", "filled") }) {
            H3 { Text("Waiting for approval") }
            P(attrs = { classes("stat") }) { Text(o.pendingProposals.toString()) }
            if (o.pendingProposals > 0) Div(attrs = { classes("row") }) {
                Button(attrs = { classes("btn", "tonal"); onClick { router.go(Place.Proposals) } }) { Text("Review") }
            }
        }
        SignInAnotherBrowser(api, o)
    }
}

/** "Sign in a browser": a short code to type on another computer. */
@Composable
private fun SignInAnotherBrowser(api: BatchWiseApi, o: Overview) {
    val scope = rememberCoroutineScope()
    var offer by remember { mutableStateOf<CodeOffer?>(null) }
    var person by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    Div(attrs = { classes("card", "stack") }) {
        H3 { Text("Sign in another browser") }
        val current = offer
        if (current != null) {
            P(attrs = { classes("qr-code") }) { Text(current.code) }
            P(attrs = { classes("muted", "small") }) { Text("Type it on the other browser's sign-in page. It works once, for 10 minutes.") }
        } else {
            P(attrs = { classes("muted", "small") }) { Text("Get a one-time code for another computer.") }
            Div(attrs = { classes("row") }) {
                Span(attrs = { classes("chip"); if (person == null) classes("on"); onClick { person = null } }) { Text("Household") }
                o.household.people.filter { it.kind.name == "MEMBER" }.forEach { p ->
                    Span(attrs = { classes("chip"); if (person == p.id) classes("on"); onClick { person = p.id } }) { Text(p.name) }
                }
            }
            Div(attrs = { classes("row") }) {
                Button(attrs = {
                    classes("btn", "tonal")
                    onClick {
                        scope.launch {
                            try { offer = api.newBrowserCode(person); error = null } catch (e: Throwable) { error = e.message }
                        }
                    }
                }) { Icon("i-key"); Text("Get a code") }
            }
        }
        error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

// ---- Sign-in ----

@Composable
private fun SignInScreen(session: SessionModel, message: String?) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var codeError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Show a QR straight away, and keep waiting for a phone to approve it.
    LaunchedEffect(Unit) { session.startQr() }
    val qr = session.qr
    LaunchedEffect(qr?.id) { if (qr != null) session.waitForPhone() }

    fun submit() {
        if (busy) return
        busy = true
        scope.launch {
            codeError = session.signInWithCode(code)
            busy = false
        }
    }

    Div(attrs = { classes("signin") }) {
        Div(attrs = { classes("brand") }) { Icon("i-kitchen"); H1 { Text("BatchWise") } }
        P(attrs = { classes("muted") }) { Text("Sign this browser in to your household. It becomes its own device you can sign out or revoke on its own.") }
        message?.let { Div(attrs = { classes("banner") }) { Text(it) } }
        if (window.location.protocol == "http:" && window.location.hostname !in setOf("localhost", "127.0.0.1")) {
            Div(attrs = { classes("banner") }) {
                Text("This connection isn't encrypted. On your tailnet, use the https address on port 8443 instead.")
            }
        }
        Div(attrs = { classes("ways") }) {
            Div(attrs = { classes("card", "stack") }) {
                H2 { Text("Scan with your phone") }
                P(attrs = { classes("muted", "small") }) {
                    Text("In the BatchWise app on a signed-in phone, scan this code. The browser signs in as that phone's profile.")
                }
                if (qr != null) {
                    Img(src = "data:image/svg+xml;base64," + window.btoa(qr.qrSvg), alt = "Sign-in QR code", attrs = { classes("qr") })
                    P(attrs = { classes("muted", "small") }) { Text("Code ") ; Span(attrs = { classes("qr-code") }) { Text(qr.code) } }
                    P(attrs = { classes("muted", "small") }) { Text("Waiting for your phone…") }
                } else {
                    Button(attrs = { classes("btn", "tonal"); onClick { scope.launch { session.startQr() } } }) { Icon("i-qr"); Text("Show a new code") }
                }
                session.qrMessage?.let { P(attrs = { classes("small") }) { Text(it) } }
            }
            Div(attrs = { classes("card", "stack") }) {
                H2 { Text("Enter a code") }
                P(attrs = { classes("muted", "small") }) {
                    Text("On the server, run ")
                    Span(attrs = { classes("chip") }) { Text("batchwise-server pair --browser") }
                    Text(" (add --person NAME to sign in as someone). A signed-in browser can also give you one. A pasted pairing link works too.")
                }
                Div(attrs = { classes("field") }) {
                    Label(forId = "code") { Text("Code") }
                    Input(InputType.Text, attrs = {
                        id("code")
                        classes("code")
                        attr("autocomplete", "off")
                        attr("spellcheck", "false")
                        attr("placeholder", "XXXX-XXXX")
                        value(code)
                        onInput { code = it.value }
                        onKeyDown { e -> if ((e.nativeEvent as KeyboardEvent).key == "Enter") submit() }
                    })
                }
                Div(attrs = { classes("row") }) {
                    Button(attrs = { classes("btn"); if (busy) disabled(); onClick { submit() } }) { Icon("i-key"); Text("Sign in") }
                }
                codeError?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
            }
        }
    }
}
