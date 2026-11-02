package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.state.ProposalView
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// ---- What the server sends (server/Inbox.kt, web/Api.kt ProposalView and AuditView) ----

@Serializable
data class InboxNotice(
    val id: String,
    /** thaw, batch, prep, check, proposal or name. */
    val kind: String,
    val title: String,
    val body: String,
    val itemId: String? = null,
    val proposalId: String? = null,
    val personId: String? = null,
    val personName: String? = null,
    val to: String? = null,
    val count: Double? = null,
    val urgent: Boolean = false,
)

@Serializable
data class AuditView(
    val id: String,
    val seq: Long,
    val at: String,
    val actorName: String,
    val summary: String,
    val changes: List<String>,
    val proposalId: String? = null,
    val undoOf: String? = null,
    val undone: Boolean = false,
    val undoable: Boolean = false,
    val byAssistant: Boolean = false,
)

/** An approval or an undo the server refused because something changed since; it can be done anyway. */
data class Conflict(val id: String, val message: String)

/** Where read marks are kept: this browser, like the phone keeps its own. */
interface ReadStore {
    fun read(): Set<String>
    fun write(ids: Set<String>)
}

class LocalReadStore(private val key: String = "bw-inbox-read") : ReadStore {
    private val checks = LocalCheckStore()
    override fun read() = checks.read(key)
    override fun write(ids: Set<String>) = checks.write(key, ids)
}

/** Runs [block], turning the server's refusals into a message; signing out (401) and cancelling go up. */
private suspend fun attempt(onError: (ApiException) -> Unit, block: suspend () -> Unit): Boolean = try {
    block()
    true
} catch (e: ApiException) {
    if (e.status == 401) throw e
    onError(e)
    false
} catch (e: CancellationException) {
    throw e
}

private fun str(s: String) = JsonPrimitive(s).toString()

// ---- Inbox ----

/**
 * The Inbox: what the kitchen wants from someone, worked out by the server
 * each time. A notice goes away for everyone once someone deals with it; read
 * marks are this browser's, as each phone keeps its own.
 */
class InboxModel(private val api: BatchWiseApi, private val reads: ReadStore = LocalReadStore()) {
    var notices: List<InboxNotice>? by mutableStateOf(null)
        private set
    var read: Set<String> by mutableStateOf(reads.read())
        private set
    var error: String? by mutableStateOf(null)
    var note: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    val unread: Int get() = notices.orEmpty().count { it.id !in read }

    suspend fun load() {
        if (attempt({ error = it.message }) { notices = api.inbox() }) error = null
    }

    /** Marks what's showing read. Marks for notices that are gone are dropped, so the list stays small. */
    fun markAllRead() {
        val current = notices.orEmpty().map { it.id }.toSet()
        read = current
        reads.write(current)
    }

    fun markRead(id: String) {
        val current = notices.orEmpty().map { it.id }.toSet()
        read = (read + id).filter { it in current }.toSet()
        reads.write(read)
    }

    private suspend fun act(done: String, block: suspend () -> Unit): Boolean {
        busy = true
        val ok = attempt({ error = it.message }, block)
        busy = false
        if (ok) {
            error = null
            note = done
            load()
        }
        return ok
    }

    /** Takes a thaw step out of the freezer: all of it, or the count it needs. */
    suspend fun takeOut(n: InboxNotice) = act("Moved to the ${n.to ?: "fridge"}") {
        api.tool("move_inventory", buildJsonObject {
            put("id", n.itemId!!)
            put("to", n.to ?: "fridge")
            n.count?.let { put("count", it) }
        })
    }

    /** The answer to a quick check: still there, or gone. */
    suspend fun stillHave(n: InboxNotice) = act("Noted") { api.post("/api/inventory/checked", """{"ids":[${str(n.itemId!!)}]}""") }

    suspend fun gone(n: InboxNotice) = act("Marked out") { api.post("/api/inventory/${BatchWiseApi.enc(n.itemId!!)}/level", """{"level":"out"}""") }
}

// ---- Proposals ----

/**
 * Changes an assistant proposed. Approving refuses when someone changed the
 * same records since ([conflict]); the person can then approve it anyway.
 */
class ProposalsModel(private val api: BatchWiseApi) {
    /** true: waiting ones; false: the ones already decided. */
    var waiting by mutableStateOf(true)
    var proposals: List<ProposalView>? by mutableStateOf(null)
        private set
    var conflict: Conflict? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
    var note: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    suspend fun load() {
        val ok = attempt({ error = it.message }) {
            proposals = api.proposals(if (waiting) "pending" else null)
                .filter { waiting || it.status != "pending" }
                .sortedByDescending { if (waiting) it.createdAt else it.decidedAt ?: it.createdAt }
        }
        if (ok) error = null
    }

    suspend fun show(waitingOnes: Boolean) {
        waiting = waitingOnes
        conflict = null
        load()
    }

    private suspend fun act(done: String, block: suspend () -> Unit): Boolean {
        busy = true
        conflict = null
        val ok = attempt({ error = it.message }, block)
        busy = false
        if (ok) {
            error = null
            note = done
            load()
        }
        return ok
    }

    suspend fun approve(p: ProposalView, force: Boolean = false): Boolean {
        busy = true
        conflict = null
        val ok = attempt({ e ->
            if (e.status == 409 && !force) conflict = Conflict(p.id, e.message ?: "changed since") else error = e.message
        }) { api.post("/api/proposals/${BatchWiseApi.enc(p.id)}/approve" + if (force) "?force=true" else "", "{}") }
        busy = false
        if (ok) {
            error = null
            note = "Approved: ${p.summary}"
            load()
        }
        return ok
    }

    suspend fun reject(p: ProposalView) = act("Rejected: ${p.summary}") { api.post("/api/proposals/${BatchWiseApi.enc(p.id)}/reject", "{}") }

    /** Takes a decision back: a rejected one waits again; an approved one is undone first. */
    suspend fun reopen(p: ProposalView) = act("Waiting again: ${p.summary}") { api.post("/api/proposals/${BatchWiseApi.enc(p.id)}/reopen", "{}") }

    fun dismissConflict() {
        conflict = null
    }
}

// ---- History ----

/** The change history: every change from the phones, the browsers and the assistants, newest first, each undoable once. */
class HistoryModel(private val api: BatchWiseApi) {
    var events: List<AuditView>? by mutableStateOf(null)
        private set
    var onlyAssistants by mutableStateOf(false)
    var filter by mutableStateOf("")
    var limit by mutableStateOf(100)
        private set
    var conflict: Conflict? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
    var note: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    val shown: List<AuditView>
        get() = events.orEmpty()
            .filter { !onlyAssistants || it.byAssistant }
            .filter { e -> filter.isBlank() || e.summary.contains(filter.trim(), true) || e.actorName.contains(filter.trim(), true) || e.changes.any { it.contains(filter.trim(), true) } }

    /** The server sends the latest [limit] changes oldest first; they're shown newest first. */
    suspend fun load() {
        if (attempt({ error = it.message }) { events = api.audit(limit).sortedByDescending { it.seq } }) error = null
    }

    suspend fun more() {
        limit += 100
        load()
    }

    suspend fun undo(e: AuditView, force: Boolean = false): Boolean {
        busy = true
        conflict = null
        val ok = attempt({ x ->
            if (x.status == 409 && !force && "later changes" in (x.message ?: "")) conflict = Conflict(e.id, x.message ?: "") else error = x.message
        }) { api.post("/api/audit/${BatchWiseApi.enc(e.id)}/undo" + if (force) "?force=true" else "", "{}") }
        busy = false
        if (ok) {
            error = null
            note = "Undone: ${e.summary}"
            load()
        }
        return ok
    }

    fun dismissConflict() {
        conflict = null
    }
}
