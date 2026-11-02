package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import io.github.wellnoted.batchwise.core.state.ProposalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.js.Date

/** "Sun 1 Nov, 7:42 pm" in this browser's time zone. */
internal fun whenText(iso: String): String {
    val d = Date(iso)
    if (d.getTime().isNaN()) return iso
    return d.toLocaleString("en-US", dateLocaleOptions {
        weekday = "short"; day = "numeric"; month = "short"; hour = "numeric"; minute = "2-digit"
    })
}

@Composable
private fun Banners(note: String?, error: String?, clearNote: () -> Unit, clearError: () -> Unit) {
    LaunchedEffect(note) { if (note != null) { delay(3000); clearNote() } }
    note?.let { Div(attrs = { classes("banner") }) { Text(it) } }
    error?.let { msg ->
        Div(attrs = { classes("banner", "error", "row") }) {
            Span(attrs = { classes("grow") }) { Text(msg) }
            Button(attrs = { classes("btn", "text"); onClick { clearError() } }) { Text("Dismiss") }
        }
    }
}

// ---- Inbox ----

private val kindLabels = mapOf(
    "thaw" to "Thaw", "batch" to "Batch", "prep" to "Prep", "check" to "Check", "proposal" to "Approval", "name" to "Name this",
)

@Composable
fun InboxScreen(model: InboxModel, router: Router) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { model.load() }
    val notices = model.notices
    Div(attrs = { classes("page-head") }) {
        Div(attrs = { classes("grow") }) {
            H1 { Text("Inbox") }
            P(attrs = { classes("muted", "small") }) { Text("What the kitchen needs from someone. A notice goes away for everyone once it's done. Read marks are this browser's.") }
        }
        if (model.unread > 0) Button(attrs = { classes("btn", "outlined"); onClick { model.markAllRead() } }) { Text("Mark all read") }
    }
    Banners(model.note, model.error, { model.note = null }, { model.error = null })
    when {
        notices == null -> P(attrs = { classes("muted") }) { Text("Loading…") }
        notices.isEmpty() -> Div(attrs = { classes("card") }) { P(attrs = { classes("muted") }) { Text("Nothing needs doing. You're all caught up.") } }
        else -> Ul(attrs = { classes("list", "inbox") }) {
            notices.forEach { n ->
                val unread = n.id !in model.read
                Li(attrs = {
                    classes("notice")
                    if (unread) classes("unread")
                    if (n.urgent) classes("urgent")
                }) {
                    Span(attrs = { classes("chip") }) { Text(kindLabels[n.kind] ?: n.kind) }
                    Div(attrs = { classes("grow") }) {
                        P { Text(n.title) }
                        P(attrs = { classes("muted", "small") }) { Text(n.body + (n.personName?.let { " · $it's" } ?: "")) }
                    }
                    Div(attrs = { classes("row") }) {
                        val busy = model.busy
                        fun go(block: suspend () -> Unit) = scope.launch { model.markRead(n.id); block() }
                        when (n.kind) {
                            "thaw" -> if (n.itemId != null && n.to != null) Button(attrs = { classes("btn", "tonal"); if (busy) disabled(); onClick { go { model.takeOut(n) } } }) {
                                Text(if (n.urgent) "Take it out anyway" else "Take it out")
                            }
                            "check" -> if (n.itemId != null) {
                                Button(attrs = { classes("btn", "tonal"); if (busy) disabled(); onClick { go { model.stillHave(n) } } }) { Text("Still have it") }
                                Button(attrs = { classes("btn", "outlined"); if (busy) disabled(); onClick { go { model.gone(n) } } }) { Text("It's gone") }
                            }
                            "proposal" -> Button(attrs = { classes("btn", "tonal"); onClick { model.markRead(n.id); router.go(Place.Proposals, n.proposalId) } }) { Text("Review") }
                            else -> Unit
                        }
                        if (n.kind in setOf("thaw", "batch", "check", "name")) {
                            Button(attrs = { classes("btn", "text"); onClick { model.markRead(n.id); router.go(Place.Kitchen) } }) { Text("Open Kitchen") }
                        }
                        if (unread) Button(attrs = { classes("btn", "text"); attr("title", "Mark read"); onClick { model.markRead(n.id) } }) { Text("Read") }
                    }
                }
            }
        }
    }
}

// ---- Proposals ----

@Composable
fun ProposalsScreen(model: ProposalsModel, router: Router) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { model.load() }
    Div(attrs = { classes("page-head") }) {
        Div(attrs = { classes("grow") }) {
            H1 { Text("Proposals") }
            P(attrs = { classes("muted", "small") }) { Text("Changes an assistant asked to make. Nothing happens until someone approves. Approved ones can be taken back here or in History.") }
        }
    }
    Div(attrs = { classes("row", "tabs") }) {
        Button(attrs = { classes("chip"); if (model.waiting) classes("on"); onClick { scope.launch { model.show(true) } } }) { Text("Waiting") }
        Button(attrs = { classes("chip"); if (!model.waiting) classes("on"); onClick { scope.launch { model.show(false) } } }) { Text("Decided") }
    }
    Banners(model.note, model.error, { model.note = null }, { model.error = null })
    val list = model.proposals
    when {
        list == null -> P(attrs = { classes("muted") }) { Text("Loading…") }
        list.isEmpty() -> Div(attrs = { classes("card") }) {
            P(attrs = { classes("muted") }) { Text(if (model.waiting) "Nothing is waiting for approval." else "No decisions yet.") }
        }
        else -> Div(attrs = { classes("stack") }) {
            // The one opened from the Inbox comes first.
            list.sortedByDescending { it.id == router.sub }.forEach { p -> ProposalCard(model, p, highlighted = p.id == router.sub) }
        }
    }
}

@Composable
private fun ProposalCard(model: ProposalsModel, p: ProposalView, highlighted: Boolean) {
    val scope = rememberCoroutineScope()
    Div(attrs = { classes("card", "stack", "proposal"); if (highlighted) classes("highlight") }) {
        Div(attrs = { classes("row") }) {
            Div(attrs = { classes("grow") }) {
                H3 { Text(p.summary) }
                P(attrs = { classes("muted", "small") }) {
                    Text("From ${p.actorName} · ${whenText(p.createdAt)}")
                    if (p.status != "pending") Text(" · ${p.status.replaceFirstChar { it.uppercase() }}" + (p.decidedBy?.let { " by $it" } ?: "") + (p.decidedAt?.let { ", ${whenText(it)}" } ?: ""))
                }
            }
            Span(attrs = { classes("chip"); if (p.status == "approved") classes("on") }) { Text(p.status.replaceFirstChar { it.uppercase() }) }
        }
        ChangeLines(p.changes)
        val conflict = model.conflict?.takeIf { it.id == p.id }
        if (conflict != null) {
            Div(attrs = { classes("banner", "stack") }) {
                P { Text("Something it changes was edited after it was proposed.") }
                P(attrs = { classes("small") }) { Text(conflict.message.removePrefix("changed since it was proposed: ").let { "Since then: $it" }) }
                Div(attrs = { classes("row") }) {
                    Button(attrs = { classes("btn"); if (model.busy) disabled(); onClick { scope.launch { model.approve(p, force = true) } } }) { Text("Approve anyway") }
                    Button(attrs = { classes("btn", "text"); onClick { model.dismissConflict() } }) { Text("Cancel") }
                }
            }
        }
        Div(attrs = { classes("row") }) {
            if (p.status == "pending") {
                Button(attrs = { classes("btn"); if (model.busy) disabled(); onClick { scope.launch { model.approve(p) } } }) { Text("Approve") }
                Button(attrs = { classes("btn", "outlined"); if (model.busy) disabled(); onClick { scope.launch { model.reject(p) } } }) { Text("Reject") }
            } else {
                Button(attrs = {
                    classes("btn", "outlined")
                    if (model.busy) disabled()
                    attr("title", if (p.status == "approved") "Undo it and wait for a decision again" else "Wait for a decision again")
                    onClick { scope.launch { model.reopen(p) } }
                }) { Text(if (p.status == "approved") "Take back and reopen" else "Reopen") }
            }
        }
    }
}

@Composable
private fun ChangeLines(changes: List<String>) {
    if (changes.isEmpty()) return
    Ul(attrs = { classes("changes") }) { changes.forEach { Li { Text(it) } } }
}

// ---- History ----

@Composable
fun HistoryScreen(model: HistoryModel) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { model.load() }
    Div(attrs = { classes("page-head") }) {
        Div(attrs = { classes("grow") }) {
            H1 { Text("History") }
            P(attrs = { classes("muted", "small") }) { Text("Every change from the phones, the browsers and the assistants, newest first. Undoing one is a change of its own, so it can be undone too.") }
        }
    }
    Div(attrs = { classes("row", "tabs") }) {
        Button(attrs = { classes("chip"); if (!model.onlyAssistants) classes("on"); onClick { model.onlyAssistants = false } }) { Text("Everything") }
        Button(attrs = { classes("chip"); if (model.onlyAssistants) classes("on"); onClick { model.onlyAssistants = true } }) { Text("Assistants") }
        Div(attrs = { classes("field", "grow") }) {
            Input(InputType.Search, attrs = { attr("placeholder", "Find a change"); attr("aria-label", "Find a change"); value(model.filter); onInput { model.filter = it.value } })
        }
    }
    Banners(model.note, model.error, { model.note = null }, { model.error = null })
    val events = model.events
    when {
        events == null -> P(attrs = { classes("muted") }) { Text("Loading…") }
        model.shown.isEmpty() -> P(attrs = { classes("muted") }) { Text("No changes match.") }
        else -> {
            Ul(attrs = { classes("list", "history") }) {
                model.shown.forEach { e ->
                    Li(attrs = { classes("event"); if (e.undone) classes("undone") }) {
                        Div(attrs = { classes("grow", "stack") }) {
                            Div(attrs = { classes("row") }) {
                                P(attrs = { classes("grow") }) { Text(e.summary) }
                                if (e.byAssistant) Span(attrs = { classes("chip") }) { Text(if (e.proposalId != null) "Approved proposal" else "Assistant") }
                                if (e.undone) Span(attrs = { classes("chip") }) { Text("Undone") }
                            }
                            P(attrs = { classes("muted", "small") }) { Text("${e.actorName} · ${whenText(e.at)}") }
                            if (e.changes.size > 1 || e.changes.singleOrNull() != e.summary) ChangeLines(e.changes)
                            model.conflict?.takeIf { it.id == e.id }?.let { c ->
                                Div(attrs = { classes("banner", "stack") }) {
                                    P(attrs = { classes("small") }) { Text(c.message) }
                                    Div(attrs = { classes("row") }) {
                                        Button(attrs = { classes("btn"); if (model.busy) disabled(); onClick { scope.launch { model.undo(e, force = true) } } }) { Text("Undo anyway") }
                                        Button(attrs = { classes("btn", "text"); onClick { model.dismissConflict() } }) { Text("Cancel") }
                                    }
                                }
                            }
                        }
                        if (e.undoable) Button(attrs = { classes("btn", "outlined"); if (model.busy) disabled(); onClick { scope.launch { model.undo(e) } } }) { Text("Undo") }
                    }
                }
            }
            if (events.size >= model.limit) {
                Div(attrs = { classes("row") }) {
                    Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.more() } } }) { Text("Show older changes") }
                }
            }
        }
    }
}
