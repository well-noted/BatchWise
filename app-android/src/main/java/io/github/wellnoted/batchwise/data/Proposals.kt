package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Deciding agents' proposals from the phone: one tap on a card in
 * Notifications or Proposals, with Undo, and the household's "approve
 * automatically" switch.
 *
 * The decision is the server's; the phone asks it, forgets the proposal
 * locally, and syncs at once so an approved change is here too.
 */
object Proposals {
    sealed interface Outcome {
        val message: String

        /** Decided. [onPhone] is false when the sync after approving didn't get through (the next one brings it). */
        data class Done(val approved: Boolean, val onPhone: Boolean) : Outcome {
            override val message get() = when {
                !approved -> "Dismissed"
                onPhone -> "Approved"
                else -> "Approved. It'll reach this phone on the next sync"
            }
        }

        /** It can't be approved as it is: something it changes was edited since, or it no longer fits. Still waiting. */
        data class Conflict(override val message: String) : Outcome

        /** Someone decided it on another phone first. */
        data object AlreadyDecided : Outcome {
            override val message get() = "Already decided on another phone"
        }

        data class Failed(val reason: String) : Outcome {
            override val message get() = "Couldn't reach the server: $reason"
        }
    }

    /** Approves or dismisses [id]. [force] approves even though it changed since it was suggested. */
    fun decide(store: Store, id: String, approve: Boolean, force: Boolean = false): Outcome {
        val client = SyncClient.configured(store) ?: return Outcome.Failed("no server connected")
        runCatching { client.decide(id, approve, force) }.onFailure { e ->
            if (e is SyncHttpException && e.code == 409) return Outcome.Conflict(serverReason(e))
            if (e is SyncHttpException && e.code in setOf(400, 404)) {
                SyncClient.dropPending(store, id)
                return Outcome.AlreadyDecided
            }
            return Outcome.Failed(e.message ?: "unknown error")
        }
        SyncClient.dropPending(store, id)
        val onPhone = !approve || runCatching { client.sync().error == null }.getOrDefault(false)
        return Outcome.Done(approve, onPhone)
    }

    /** Takes back a decision made with [decide]: the proposal waits again. Returns a problem to show, or null. */
    fun undo(store: Store, id: String): String? {
        val client = SyncClient.configured(store) ?: return "No server connected"
        runCatching { client.reopen(id) }.onFailure { e ->
            return if (e is SyncHttpException) "Couldn't undo: ${serverReason(e)}" else "Couldn't reach the server: ${e.message}"
        }
        runCatching { client.sync() }
        runCatching { client.pendingProposals() }
        return null
    }

    /** Approves everything waiting. Returns how many were approved and how many there were. */
    fun approveAll(store: Store): Pair<Int, Int> {
        val client = SyncClient.configured(store) ?: return 0 to 0
        val waiting = runCatching { client.pendingProposals() }.getOrElse { return 0 to 0 }
        val done = waiting.count { p -> runCatching { client.decide(p.id, true); SyncClient.dropPending(store, p.id) }.isSuccess }
        runCatching { client.sync() }
        runCatching { client.pendingProposals() }
        return done to waiting.size
    }

    /** Whether the household approves assistants' changes automatically. */
    fun autoApprove(store: Store): Boolean = store.household()?.autoApprove == true

    /** Switches it, as a household change that syncs to the server, which is where it takes effect. */
    fun setAutoApprove(store: Store, on: Boolean): Long? =
        store.commit(if (on) "Approve assistants' changes automatically" else "Ask before applying assistants' changes", listOf(Change.SetAutoApprove(on)))

    /** The server's own words from an error response ({"error": "…"}), without the HTTP framing. */
    private fun serverReason(e: SyncHttpException): String {
        val body = e.message?.substringAfter(": ", "").orEmpty()
        val said = runCatching { AppJson.parseToJsonElement(body).jsonObject["error"]!!.jsonPrimitive.content }.getOrNull()
            ?: body.ifEmpty { "HTTP ${e.code}" }
        return said.replace("since it was proposed", "since it was suggested").replaceFirstChar { it.uppercase() }
    }
}
