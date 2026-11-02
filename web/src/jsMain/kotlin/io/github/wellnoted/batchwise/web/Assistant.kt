package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

// ---- What the server sends (server assistant/Assistant.kt, Inventory.kt BarcodeLookupView) ----

@Serializable
data class AssistantModelInfo(val id: String, val name: String, val description: String? = null)

@Serializable
data class AssistantAgent(val id: String, val name: String, val defaultModel: String? = null, val models: List<AssistantModelInfo> = emptyList())

@Serializable
data class AssistantAvailability(val agents: List<AssistantAgent>)

@Serializable
data class HistoryMessage(val role: String, val text: String, val agent: String? = null)

@Serializable
data class AssistantTurn(
    val sessionId: String? = null,
    val agent: String,
    val model: String? = null,
    val text: String,
    val today: String? = null,
    val timezone: String? = null,
    val history: List<HistoryMessage> = emptyList(),
)

@Serializable
data class AssistantAction(val summary: String, val tool: String, val isError: Boolean)

@Serializable
data class TurnResult(val sessionId: String, val text: String, val actions: List<AssistantAction> = emptyList(), val agent: String, val model: String? = null)

@Serializable
data class TurnStatus(val turnId: String, val status: String, val result: TurnResult? = null, val error: String? = null)

@Serializable
data class BarcodeProductInfo(val barcode: String, val name: String, val brand: String? = null, val quantityText: String? = null)

@Serializable
data class BarcodeInfo(val barcode: String, val found: Boolean, val product: BarcodeProductInfo? = null, val foodId: String? = null, val itemIds: List<String> = emptyList(), val note: String? = null)

/** One line of the chat: the person's message, or an agent's answer with what it did. */
data class ChatLine(val fromYou: Boolean, val text: String, val agent: String? = null, val actions: List<AssistantAction> = emptyList(), val failed: Boolean = false)

/**
 * The assistant chat: a local agent CLI on the server (Claude Code or Codex)
 * working through the same tools as any assistant. A turn runs in the
 * background on the server, and the page checks back until it's done, as the
 * phone does. The chat lives in this page; reloading starts a new one.
 */
class AssistantModel(private val api: BatchWiseApi, private val today: () -> String, private val zone: () -> String?, private val pollMillis: Long = 1_500) {
    var agents: List<AssistantAgent>? by mutableStateOf(null)
        private set
    var agent: String? by mutableStateOf(null)
    /** Null is the agent's own default. */
    var model: String? by mutableStateOf(null)
    var lines: List<ChatLine> by mutableStateOf(emptyList())
        private set
    var waiting by mutableStateOf(false)
        private set
    var error: String? by mutableStateOf(null)

    private var sessionId: String? = null
    /** The agent the current session belongs to: switching agents starts a new session that's sent the chat so far. */
    private var sessionAgent: String? = null

    suspend fun load() {
        try {
            agents = api.assistant().agents
            if (agent == null) agent = agents?.firstOrNull()?.id
            error = null
        } catch (e: ApiException) {
            if (e.status == 401) throw e
            agents = emptyList()
            error = e.message
        } catch (e: CancellationException) {
            throw e
        }
    }

    fun newChat() {
        lines = emptyList()
        sessionId = null
        sessionAgent = null
        error = null
    }

    suspend fun send(text: String): Boolean {
        val clean = text.trim()
        val who = agent ?: return false
        if (clean.isEmpty() || waiting) return false
        val switching = sessionId != null && sessionAgent != who
        val history = if (switching) lines.filterNot { it.failed }.map { HistoryMessage(if (it.fromYou) "user" else "assistant", it.text, it.agent) } else emptyList()
        if (switching) sessionId = null
        lines = lines + ChatLine(true, clean)
        waiting = true
        error = null
        try {
            var status = api.startTurn(AssistantTurn(sessionId, who, model, clean, today(), zone(), history))
            while (status.status == "running") {
                delay(pollMillis)
                status = api.turn(status.turnId)
            }
            val r = status.result
            if (status.status == "done" && r != null) {
                sessionId = r.sessionId
                sessionAgent = r.agent
                lines = lines + ChatLine(false, r.text, agents?.firstOrNull { it.id == r.agent }?.name ?: r.agent, r.actions)
                return true
            }
            lines = lines + ChatLine(false, status.error ?: "The assistant couldn't answer.", failed = true)
            return false
        } catch (e: ApiException) {
            if (e.status == 401) throw e
            lines = lines + ChatLine(false, e.message ?: "The assistant couldn't answer.", failed = true)
            return false
        } catch (e: CancellationException) {
            throw e
        } finally {
            waiting = false
        }
    }
}
