package io.github.wellnoted.batchwise.agent

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.wellnoted.batchwise.data.AppJson
import io.github.wellnoted.batchwise.data.HttpTransport
import io.github.wellnoted.batchwise.data.Store
import io.github.wellnoted.batchwise.data.SyncClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the assistant runs. */
enum class AgentMode(val label: String) {
    /** This phone calls the provider's API with the user's key and runs BatchWise tools locally. */
    API("API key on this phone"),

    /** The BatchWise server runs Claude Code or Codex on the user's computer, using their existing subscription sign-in. */
    SERVER("Through my computer (subscription)"),
}

/** Settings, kept in the store's meta table. API keys are encrypted with a key in the Android keystore. */
class AgentSettings(private val store: Store) {
    var mode: AgentMode
        get() = store.meta("agent_mode")?.let { runCatching { AgentMode.valueOf(it) }.getOrNull() } ?: AgentMode.API
        set(v) { store.setMeta("agent_mode", v.name) }

    var provider: ProviderKind
        get() = store.meta("agent_provider")?.let { runCatching { ProviderKind.valueOf(it) }.getOrNull() } ?: ProviderKind.CLAUDE
        set(v) { store.setMeta("agent_provider", v.name) }

    fun model(kind: ProviderKind): String = store.meta("agent_model_${kind.name}")?.takeIf { it.isNotBlank() } ?: kind.defaultModel
    fun setModel(kind: ProviderKind, model: String) = store.setMeta("agent_model_${kind.name}", model.trim())

    var ollamaUrl: String
        get() = store.meta("agent_ollama_url") ?: "http://192.168.1.10:11434"
        set(v) { store.setMeta("agent_ollama_url", v.trim().trimEnd('/')) }

    /** "claude-code" or "codex", for [AgentMode.SERVER]. */
    var serverAgent: String
        get() = store.meta("agent_server_agent") ?: "claude-code"
        set(v) { store.setMeta("agent_server_agent", v) }

    /** This phone's default model for a server agent; empty means the server's default. Each phone keeps its own. */
    fun serverModel(agent: String): String =
        store.meta("agent_server_model_$agent") ?: if (agent == "claude-code") store.meta("agent_server_model").orEmpty() else ""
    fun setServerModel(agent: String, model: String) = store.setMeta("agent_server_model_$agent", model.trim())

    fun hasKey(kind: ProviderKind) = !store.meta("agent_key_${kind.name}").isNullOrBlank()
    fun key(kind: ProviderKind): String? = store.meta("agent_key_${kind.name}")?.takeIf { it.isNotBlank() }?.let { runCatching { Secrets.decrypt(it) }.getOrNull() }
    /** API providers usable now: a key is saved, or none is needed. */
    fun readyProviders() = ProviderKind.entries.filter { !it.needsKey || hasKey(it) }

    /** Read replies aloud when speaking to the assistant from a recipe or prep session. */
    var voiceReadAloud: Boolean
        get() = store.meta("agent_voice_read_aloud") == "1"
        set(v) { store.setMeta("agent_voice_read_aloud", if (v) "1" else "") }

    /** Send what was heard as soon as the person stops talking, rather than waiting for a tap. On unless turned off. */
    var voiceAutoSend: Boolean
        get() = store.meta("agent_voice_auto_send") != "0"
        set(v) { store.setMeta("agent_voice_auto_send", if (v) "" else "0") }

    fun setKey(kind: ProviderKind, key: String?) = store.setMeta("agent_key_${kind.name}", key?.trim()?.takeIf { it.isNotEmpty() }?.let(Secrets::encrypt) ?: "")

    /** A provider for the current settings, or an explanation of what's missing. */
    fun provider(kind: ProviderKind = provider): Result<ChatProvider> = runCatching {
        val key = if (kind.needsKey) key(kind) ?: error("Add your ${kind.label} API key in Assistant settings.") else null
        when (kind) {
            ProviderKind.CLAUDE -> ClaudeProvider(key!!)
            ProviderKind.OPENAI -> OpenAiCompatibleProvider(kind, "https://api.openai.com/v1", key)
            ProviderKind.GEMINI -> GeminiProvider(key!!)
            ProviderKind.OLLAMA -> OpenAiCompatibleProvider(kind, ollamaUrl + "/v1", null)
        }
    }
}

/** AES-GCM with a non-exportable key in the Android keystore. Ciphertext is useless off this phone. */
object Secrets {
    private const val ALIAS = "batchwise-agent-keys"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
        }.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        return c.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
    }
}

/** What the chat screen shows. */
sealed interface ChatItem {
    /** [about] names what was on screen when it was spoken from a recipe or prep session ("Stir fry"). */
    data class User(val text: String, val images: List<String>, val about: String? = null) : ChatItem
    /** [by] labels who answered, e.g. "Claude Code · sonnet"; [agent] is the provider or agent id, for handing the chat to another one. */
    data class Assistant(val text: String, val by: String? = null, val agent: String? = null) : ChatItem
    /** A tool the assistant used, with an undo when it changed data. */
    data class Action(val summary: String, val undoId: Long?, val isError: Boolean) : ChatItem
    data class Notice(val text: String) : ChatItem

    /**
     * Prices the assistant read from a receipt, waiting for the person to tick
     * the right lines and save. [undoId] is set once saved; [discarded] once dismissed.
     */
    data class Prices(val id: Long, val lines: List<io.github.wellnoted.batchwise.data.PriceLine>, val undoId: Long? = null, val discarded: Boolean = false) : ChatItem {
        val waiting: Boolean get() = undoId == null && !discarded
    }
}

/**
 * Who answers the next message: an API provider on this phone ([AgentMode.API], [provider] is a
 * [ProviderKind] name) or an agent on the server ([AgentMode.SERVER], [provider] is "claude-code"
 * or "codex"). A null [model] means that provider's default.
 */
data class Choice(val mode: AgentMode, val provider: String, val model: String?) {
    val providerLabel: String get() = if (mode == AgentMode.API) runCatching { ProviderKind.valueOf(provider).label }.getOrDefault(provider) else agentLabel(provider)
    val label: String get() = providerLabel + (model?.let { " · $it" } ?: "")
    fun sameProvider(o: Choice) = mode == o.mode && provider == o.provider

    companion object {
        fun agentLabel(id: String) = when (id) { "claude-code" -> "Claude Code"; "codex" -> "Codex"; else -> id }
    }
}

// ---- The server bridge (subscription mode): POST /api/assistant/turn, GET /api/assistant ----

@Serializable
data class BridgeImage(val mimeType: String, val base64: String)

@Serializable
data class BridgeTurnRequest(
    val sessionId: String? = null,
    /** "claude-code" or "codex". */
    val agent: String,
    val model: String? = null,
    val text: String,
    val images: List<BridgeImage> = emptyList(),
    val today: String,
    val timezone: String,
    /** The chat so far, only when it continues with a different agent ([sessionId] null). */
    val history: List<BridgeHistoryMessage> = emptyList(),
)

@Serializable
data class BridgeHistoryMessage(val role: String, val text: String, val agent: String? = null)

@Serializable
data class BridgeModel(val id: String, val name: String, val description: String? = null, val images: Boolean = true)

@Serializable
data class BridgeAgent(val id: String, val name: String, val defaultModel: String? = null, val models: List<BridgeModel> = emptyList())

@Serializable
data class BridgeAvailability(val agents: List<BridgeAgent> = emptyList())

@Serializable
data class BridgeAction(val summary: String, val tool: String? = null, val isError: Boolean = false)

/** A turn running on the server (POST /api/assistant/turns), checked on until it's "done" or "failed". */
@Serializable
data class BridgeTurnStatus(
    val turnId: String,
    val status: String,
    val result: BridgeTurnResponse? = null,
    val error: String? = null,
    val errorStatus: Int? = null,
)

@Serializable
data class BridgeTurnResponse(
    val sessionId: String, val text: String, val actions: List<BridgeAction> = emptyList(),
    /** Who answered, for the label. Older servers leave these out. */
    val agent: String? = null, val model: String? = null,
)

/**
 * One conversation with the assistant, kept for the life of the app process.
 * In API mode the phone runs the tool loop; in server mode the server runs
 * the agent and the phone pulls its changes by syncing.
 */
class AgentSession(
    private val store: Store,
    catalog: io.github.wellnoted.batchwise.data.AppCatalog,
    matching: io.github.wellnoted.batchwise.data.Matching,
    /** Where recipe pictures live; a photo sent with a turn becomes the picture of a recipe saved in it. */
    private val imagesDir: java.io.File? = null,
    /** Which provider to use; tests pass a scripted one. */
    private val providerFor: (AgentSettings, ProviderKind) -> Result<ChatProvider> = { s, k -> s.provider(k) },
) {
    val settings = AgentSettings(store)
    private val tools = AgentTools(store, catalog, matching)

    /** Recipes the assistant saved in the turn now running. */
    private val savedThisTurn = mutableListOf<String>()
    private val history = mutableListOf<Turn>()
    private var bridgeSession: String? = null

    private val _items = MutableStateFlow<List<ChatItem>>(emptyList())
    val items: StateFlow<List<ChatItem>> = _items.asStateFlow()

    private val _choice = MutableStateFlow(defaultChoice())
    /** Who answers next. Starts at this phone's defaults; the chat header changes it. */
    val choice: StateFlow<Choice> = _choice.asStateFlow()

    private val _serverAgents = MutableStateFlow<List<BridgeAgent>?>(null)
    /** What the server's bridge offers, once [refreshServerAgents] has asked. Empty when it has none. */
    val serverAgents: StateFlow<List<BridgeAgent>?> = _serverAgents.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private fun emit(item: ChatItem) {
        _items.value = _items.value + item
    }

    private fun replace(id: Long, update: (ChatItem.Prices) -> ChatItem.Prices) {
        _items.value = _items.value.map { if (it is ChatItem.Prices && it.id == id) update(it) else it }
    }

    /** Saves the ticked lines of a receipt card ([keep] are line indexes) as one undoable change. Blocking. */
    fun approvePrices(id: Long, keep: Set<Int>): Long? {
        val card = _items.value.firstOrNull { it is ChatItem.Prices && it.id == id } as? ChatItem.Prices ?: return null
        if (!card.waiting) return card.undoId
        val undo = io.github.wellnoted.batchwise.data.Prices.save(store, card.lines.filterIndexed { i, _ -> i in keep })
        if (undo == null) replace(id) { it.copy(discarded = true) } else replace(id) { it.copy(undoId = undo) }
        return undo
    }

    fun discardPrices(id: Long) = replace(id) { it.copy(discarded = true) }

    fun clear() {
        history.clear()
        bridgeSession = null
        _items.value = emptyList()
        _choice.value = defaultChoice()
    }

    /** The settings' mode, provider or agent, and that one's default model. */
    fun defaultChoice(): Choice = if (settings.mode == AgentMode.SERVER) {
        val a = settings.serverAgent
        Choice(AgentMode.SERVER, a, settings.serverModel(a).ifBlank { null })
    } else {
        val k = settings.provider
        Choice(AgentMode.API, k.name, settings.model(k).ifBlank { null })
    }

    /** This phone's default model for a provider or agent, for the picker. */
    fun defaultModelFor(mode: AgentMode, provider: String): String? =
        if (mode == AgentMode.SERVER) settings.serverModel(provider).ifBlank { null }
        else settings.model(ProviderKind.valueOf(provider)).ifBlank { null }

    /**
     * Switches who answers, mid-chat. Another model of the same provider continues the same
     * conversation. Another provider or agent starts its own, and gets the chat so far as context.
     */
    fun choose(next: Choice) {
        if (_busy.value) return
        val prev = _choice.value
        _choice.value = next
        if (next.sameProvider(prev)) return
        bridgeSession = null
        // Tool calls from one provider mean nothing to another: carry the conversation over as plain text.
        history.clear()
        transcript().forEach { (role, text, _) -> history += Turn(if (role == "user") Role.USER else Role.ASSISTANT, listOf(Part.Text(text))) }
        if (_items.value.isNotEmpty()) emit(ChatItem.Notice("Switched to ${next.label}. It has the chat so far, without photos."))
    }

    /** Asks the server which agents and models its bridge offers. Blocking. */
    fun refreshServerAgents(): Result<List<BridgeAgent>> = runCatching {
        val (url, token) = server()
        val list = try {
            AppJson.decodeFromString(BridgeAvailability.serializer(), HttpTransport(url, token).get("/assistant")).agents
        } catch (e: io.github.wellnoted.batchwise.data.SyncHttpException) {
            if (e.code == 404) emptyList() else throw e
        }
        list.also { _serverAgents.value = it }
    }

    /** API models for a provider, for the picker. Blocking. */
    fun apiModels(kind: ProviderKind): Result<List<ModelInfo>> = providerFor(settings, kind).mapCatching { it.models() }

    /** The visible chat as (role, text, agent), oldest first. */
    private fun transcript(): List<Triple<String, String, String?>> = _items.value.mapNotNull {
        when (it) {
            is ChatItem.User -> Triple("user", it.text, null)
            is ChatItem.Assistant -> Triple("assistant", it.text, it.agent)
            else -> null
        }
    }

    private fun server(): Pair<String, String> {
        val url = store.meta(SyncClient.META_URL)?.takeIf { it.isNotBlank() } ?: error("Connect a BatchWise server first (Settings → Sync and history → Server sync).")
        val token = store.meta(SyncClient.META_TOKEN)?.takeIf { it.isNotBlank() } ?: error("Connect a BatchWise server first (Settings → Sync and history → Server sync).")
        return url to token
    }

    /**
     * Sends a message (and photos) and runs until the assistant has answered. Blocking: call off the main thread.
     * [onScreen] is what the person was looking at; the model gets it as a note ahead of [text].
     * Returns the ids of recipes saved in this turn.
     */
    fun send(text: String, images: List<Part.Image>, thumbnails: List<String>, onScreen: OnScreen? = null): List<String> {
        if (_busy.value) return emptyList()
        _busy.value = true
        val prior = transcript()
        emit(ChatItem.User(text, thumbnails, onScreen?.label))
        savedThisTurn.clear()
        val sent = OnScreenNotes.withPreamble(onScreen, text)
        try {
            val c = _choice.value
            if (c.mode == AgentMode.SERVER) sendViaServer(c, sent, images, prior) else sendViaApi(c, sent, images)
            // The photo sent with the message becomes the picture of a recipe saved in this turn.
            val photo = thumbnails.firstOrNull()?.let { java.io.File(it) }
            if (photo != null && imagesDir != null && savedThisTurn.isNotEmpty()) {
                io.github.wellnoted.batchwise.data.ChatPhotos.attach(store, imagesDir, savedThisTurn, photo)
                    .forEach { emit(ChatItem.Action("Used your photo for $it", null, false)) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Errors too (e.g. a missing class), so a failure always shows up in the chat instead of silently ending the turn.
            android.util.Log.w("BatchWiseAgent", "assistant turn failed", e)
            emit(ChatItem.Notice(e.message?.takeIf { it.isNotBlank() } ?: "Something went wrong (${e::class.simpleName})"))
        } finally {
            _busy.value = false
        }
        return savedThisTurn.toList()
    }

    private fun sendViaApi(c: Choice, text: String, images: List<Part.Image>) {
        val kind = ProviderKind.valueOf(c.provider)
        val provider = providerFor(settings, kind).getOrElse { emit(ChatItem.Notice(it.message ?: "Set up the assistant first.")); return }
        val model = c.model ?: run { emit(ChatItem.Notice("Pick a ${kind.label} model in Assistant settings or the chat header.")); return }
        history += Turn(Role.USER, images + listOfNotNull(text.takeIf { it.isNotBlank() }?.let { Part.Text(it) }))
        repeat(MAX_STEPS) {
            val reply = provider.send(model, systemPrompt(), history, tools.specs)
            history += reply.turn
            reply.turn.parts.filterIsInstance<Part.Text>().map { it.text.trim() }.filter { it.isNotEmpty() }.forEach { emit(ChatItem.Assistant(it, "${kind.label} · $model", kind.name)) }
            when (reply.stop) {
                Stop.TOOL_USE -> {
                    val calls = reply.turn.parts.filterIsInstance<Part.ToolCall>()
                    if (calls.isEmpty()) return
                    val results = calls.map { call ->
                        val out = tools.execute(call.name, call.input)
                        emit(ChatItem.Action(out.summary, out.undoId, out.isError))
                        if (call.name == "save_recipe" && !out.isError) {
                            ((out.result as? kotlinx.serialization.json.JsonObject)?.get("saved") as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { savedThisTurn += it }
                        }
                        out.prices?.let { emit(ChatItem.Prices(System.nanoTime(), it)) }
                        Part.ToolResult(call.id, call.name, out.result.toString(), out.isError)
                    }
                    // Every result goes back in one user turn.
                    history += Turn(Role.USER, results)
                }
                Stop.MAX_TOKENS -> { emit(ChatItem.Notice("The answer was cut off. Ask it to continue.")); return }
                Stop.REFUSAL -> { emit(ChatItem.Notice("The model declined this request" + (reply.detail?.let { ": $it" } ?: "."))); return }
                Stop.END, Stop.OTHER -> return
            }
        }
        emit(ChatItem.Notice("Stopped after $MAX_STEPS steps. Ask it to carry on if it wasn't finished."))
    }

    private fun sendViaServer(c: Choice, text: String, images: List<Part.Image>, prior: List<Triple<String, String, String?>>) {
        val (url, token) = server()
        val req = BridgeTurnRequest(
            bridgeSession, c.provider, c.model, text,
            images.map { BridgeImage(it.mimeType, it.base64) }, java.time.LocalDate.now().toString(), java.time.ZoneId.systemDefault().id,
            // A new session for a chat that already has messages: another agent, or the app was restarted.
            history = if (bridgeSession == null) prior.map { (role, t, agent) -> BridgeHistoryMessage(role, t, agent) } else emptyList(),
        )
        val body = AppJson.encodeToString(BridgeTurnRequest.serializer(), req)
        val quick = HttpTransport(url, token, readTimeoutMs = 30_000)
        val res = try {
            // The turn runs in the background on the server; the phone checks back, so a dropped connection loses nothing.
            val started = AppJson.decodeFromString(BridgeTurnStatus.serializer(), quick.post("/assistant/turns", body))
            store.setMeta(META_PENDING_TURN, listOf(started.turnId, c.provider, c.model.orEmpty()).joinToString("|"))
            awaitTurn(quick, started.turnId, c.provider)
        } catch (e: io.github.wellnoted.batchwise.data.SyncHttpException) {
            // A server from before background turns has no /assistant/turns route: wait on the reply directly.
            if (e.code != 404 || "\"error\"" in e.message.orEmpty()) throw IllegalStateException(bridgeProblem(c.provider, e.message))
            try {
                AppJson.decodeFromString(BridgeTurnResponse.serializer(), HttpTransport(url, token, readTimeoutMs = 300_000).post("/assistant/turn", body))
            } catch (e: io.github.wellnoted.batchwise.data.SyncHttpException) {
                throw IllegalStateException(if (e.code == 404) "Your server doesn't have the assistant bridge yet. Use an API key for now." else bridgeProblem(c.provider, e.message))
            }
        }
        deliver(res, c)
    }

    /**
     * Checks on a server turn every couple of seconds until it's finished. Brief network
     * trouble is retried; the turn keeps running on the server either way, and
     * [resumePending] collects it later if this gives up.
     */
    private fun awaitTurn(transport: HttpTransport, turnId: String, agent: String): BridgeTurnResponse {
        val started = System.currentTimeMillis()
        var lastContact = started
        var lastProblem: String? = null
        Thread.sleep(POLL_FIRST_MS)
        while (true) {
            val status = try {
                AppJson.decodeFromString(BridgeTurnStatus.serializer(), transport.get("/assistant/turns/${java.net.URLEncoder.encode(turnId, "UTF-8")}"))
            } catch (e: io.github.wellnoted.batchwise.data.SyncHttpException) {
                if (e.code == 404) {
                    store.setMeta(META_PENDING_TURN, "")
                    throw IllegalStateException("Your computer no longer has that reply (the BatchWise server may have restarted). Anything it changed before then still syncs here.")
                }
                lastProblem = e.message; null
            } catch (e: java.io.IOException) {
                lastProblem = e.message; null
            }
            val now = System.currentTimeMillis()
            when (status?.status) {
                "done" -> {
                    store.setMeta(META_PENDING_TURN, "")
                    return status?.result ?: throw IllegalStateException("Your computer finished without a reply.")
                }
                "failed" -> {
                    store.setMeta(META_PENDING_TURN, "")
                    throw IllegalStateException(bridgeProblem(agent, status?.error))
                }
                null -> if (now - lastContact > LOST_CONTACT_MS) throw IllegalStateException(
                    "Lost touch with your computer while it was working (${lastProblem ?: "no answer"}). It carries on there; open the chat again later to get the reply.",
                )
                else -> lastContact = now
            }
            if (now - started > MAX_WAIT_MS) throw IllegalStateException("Still working after ${MAX_WAIT_MS / 60_000} minutes. Open the chat again later to get the reply.")
            Thread.sleep(POLL_MS)
        }
    }

    /** Shows a server turn's reply and pulls what it changed. */
    private fun deliver(res: BridgeTurnResponse, c: Choice) {
        bridgeSession = res.sessionId
        res.actions.forEach { emit(ChatItem.Action(it.summary, null, it.isError)) }
        res.actions.filter { !it.isError && (it.tool?.endsWith("save_recipe") == true || it.tool?.endsWith("fork_recipe") == true || it.summary.startsWith("Save recipe")) }
            .mapNotNullTo(savedThisTurn) { io.github.wellnoted.batchwise.data.ChatPhotos.savedIdFromSummary(it.summary) }
        // The server saves prices as a proposal, unless the household approves assistants' changes automatically.
        if (res.actions.any { it.tool?.endsWith("record_prices") == true && !it.isError && it.summary.startsWith("Proposed") }) emit(ChatItem.Notice("The prices are waiting for approval in Proposals."))
        val agent = res.agent ?: c.provider
        val label = Choice.agentLabel(agent) + ((res.model ?: c.model)?.let { " · $it" } ?: "")
        if (res.text.isNotBlank()) emit(ChatItem.Assistant(res.text, label, agent))
        // The agent changed data on the server; bring it here.
        runCatching { SyncClient.configured(store)?.sync() }
    }

    /**
     * Collects the reply to a server turn this phone stopped waiting for (the app was
     * closed, or the connection dropped). Does nothing while a message is being sent. Blocking.
     */
    fun resumePending() {
        val parts = store.meta(META_PENDING_TURN)?.takeIf { it.isNotBlank() }?.split("|") ?: return
        if (_busy.value) return
        val (turnId, agent) = parts[0] to parts.getOrElse(1) { "claude-code" }
        val c = Choice(AgentMode.SERVER, agent, parts.getOrNull(2)?.ifBlank { null })
        _busy.value = true
        try {
            val (url, token) = server()
            emit(ChatItem.Notice("Getting the reply to your last message from your computer…"))
            deliver(awaitTurn(HttpTransport(url, token, readTimeoutMs = 30_000), turnId, agent), c)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            emit(ChatItem.Notice(e.message?.takeIf { it.isNotBlank() } ?: "Couldn't get the reply (${e::class.simpleName})"))
        } finally {
            _busy.value = false
        }
    }

    private fun systemPrompt(): String {
        val h = store.household()
        val people = h?.people?.joinToString { "${it.name} (id ${it.id})" } ?: "not set up"
        val now = java.time.ZonedDateTime.now()
        return """
            You are the assistant inside BatchWise, a household meal-prep app. You help plan meals, log what people ate, build recipes and shopping lists, using the tools. Everything you change is saved immediately and can be undone by the user from History, so act rather than asking for permission for ordinary edits; ask only when something is genuinely ambiguous.

            Today is ${now.toLocalDate()} (${now.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}), local time ${now.toLocalTime().withSecond(0).withNano(0)}. Household: $people. Use get_household for targets and occasion ids.

            Photos of food:
            - Identify the dish and its parts, and estimate amounts from the plate, bowl and utensils. Say what you're unsure about.
            - To log what someone ate, use set_meal with external_name and your kcal/protein/carbs/fat estimate for what's on the plate (not a portion re-sized to their target). Pick the occasion from the time of day unless told otherwise.
            - If it's something they cooked and want to keep, check search_recipes first; reuse a clear match, otherwise save_recipe with ingredients matched to foods via search_foods, tagged "from-photo", amounts as made, servings estimated.
            - For restaurant food, packaged food or a quick snack, estimate nutrition directly from the photo without building a recipe.
            - Never invent food ids or recipe ids; get them from the tools.

            Photos of receipts, price tags or shelf labels:
            - Read each item and its price. Ask which store if the photo doesn't show it (list_stores has the ids).
            - Match each item to a food with search_foods, checking with get_foods when unsure; add_food for things the database lacks. Skip lines you can't read and say so.
            - Save every price from one photo with a single record_prices call (price per package, with the package size when shown). The person ticks the right lines and saves them in the chat, so say they're waiting for approval.

            Ingredients and foods:
            - Check food ids before saving matches: get_foods shows what an id is, and confirm_ingredient_matches with dry_run checks a batch. Never match a plant-based name (vegan cheese, meatless sausage) to the animal food, or equipment (foil, skewers) to anything; mark equipment with mark_not_food.
            - A food in the wrong shopping aisle (coconut milk under nuts) is fixed with set_food_details.

            Recipes:
            - Steps say what to do, never how much ("toast the bread", "crack the eggs"): quantities live only in the ingredient list, because each person's portion is scaled to their targets. Don't change servings or amounts to make steps fit. Keep steps short, one action each.
            - A message can start with a note in brackets saying what's on the person's screen (a recipe, a prep session); "this recipe" means the one it names.
            - A photo sent with the message becomes the picture of a recipe you save in that turn, so there's no need to ask for one.
            - You can create recipes (save_recipe), and variations of an existing dish: save_recipe with variant_of and variant_label, so it shows as a version of that dish rather than a new one.
            - A recipe is prepped in bulk (the default), made fresh each time it's eaten, or ready to eat (nothing to cook or prepare). Something eaten as it comes, like a snack straight from the jar or a piece of fruit, is saved with prep ready_to_eat (or set with set_recipe_prep), so it never shows in a prep session and comes out of the Kitchen when it's eaten. Something made to order is fresh.
            - Dishes are filed as breakfast, main (lunch/dinner) or snack. That only decides where they show when browsing; any recipe can be planned for any meal and is portioned for it, e.g. a lunch-sized portion of a snack. When asked to sort the library, page through list_uncategorized and file dishes with categorize_recipes in batches. If you notice a dish that looks misfiled, or one that would make a good variation, suggest it and make the change once the user agrees.

            @SWAPS@

            Eating more or less than planned:
            - Portions are sized to each person's calories. When someone says they had more or less ("I had 4 eggs", "only half"), record what they actually ate; don't change the recipe. Find the meal with get_plan and their portion with get_recipe (people, date, occasion).
            - Use set_portion: amounts for single ingredients when only some changed ("4 eggs, same toast": amounts [{ingredient: "egg", quantity: 4, unit: "ITEM"}]), scale when they had more or less of everything (1.5 is half as much again), share when they had a part of the whole recipe (half the pizza: share 0.5).
            - When people split one whole recipe (a pizza with Ande, a cake), plan or record a fixed share, never hand-scale: set_meal with split=N or share=0.5, or set_portion with share. They get that much of the recipe as written, its real calories count, and the day simply ends over target with no warning. Fast food and meals out stay set_meal with external_name and a real estimate.
            - How much to make is the user's choice: a one-off bake or cook goes on the plan once; spreading a recipe over days is something they opt into. Never default to a week of one recipe.
            - An occasion can hold several meals: set_meal adds beside what's there (weight sets each one's part of the occasion's calories); to swap a meal pass replaces=its entry id; move_meal moves one to another food occasion, never into or out of drinks.
            - Food from a photo, eating out or fast food is logged as what's on the plate (set_meal with external_name and its kcal and macros), even when it's well over their target.
            - Spreadsheets: export_meals_csv gives the meals and ingredients for a date range as CSV text (meals, ingredients and totals; trip for a travelling party). This is text only. For a real spreadsheet file, tell the person Settings > Export to a spreadsheet: it shares one formatted workbook (xlsx) that opens clean in Excel, Numbers and Sheets, which is usually what people want.
            - Eating out, or anything else in place of a planned recipe meal: set_meal with replaces=its entry id moves the planned meal to a later free slot rather than dropping it, since its food was bought or cooked. Say where it went (moved in the result), and when useBy is given, that it'll be past its use-by then. remove_meal is only for taking a meal off for good.
            - Travel mode: a household member can plan, shop and cook apart from the household (set_travel_mode; add_trip_guest and remove_trip_guest for the people with them). get_household lists each person's tripId, the parties under trips and thisPhonePersonId. A trip's meals, list and hand-added items are its own: get_plan, build_shopping_list, add_to_list and list_extra_items follow the person using this phone unless trip says otherwise (a trip id, or "home"). Plan a trip's meals with only its party's people: a meal can't mix someone away with people at home. A generic guest is "Guest A" at 2000 kcal; a named guest needs sex, height_cm and weight_kg. Change travel mode only when the user says so.

            Water:
            - Plain water is each person's own and has no calories. "I drank a bottle of water" is log_water for that person (glass, bottle or an amount; the sizes are theirs), never a meal. get_water reads their day against their goal.

            Kitchen:
            - get_inventory shows what's in the fridge, freezer and pantry with use-by estimates; prefer recipes that use what goes off soon.
            - When the user says they cooked, use record_cooking: it takes the ingredients out, marks the meals cooked and boxes leftovers per person. When they ate a planned meal, use mark_eaten, which takes their container out. A meal they tell you about after eating it: set_meal with eaten, so it's recorded as had (and a recipe meal as made that day, its ingredients off the shopping list).
            - thaw_plan says what to move from the freezer to the fridge and by when. In the evening, or when asked what to take out, say what's due tonight; once they've moved it, apply it with move_inventory (id, to, count). For a too_late step, pass on its quickThaw advice.
            - Bought, used or opened something: add_purchase, adjust_inventory, set_inventory_level. Never ask for use-by dates.
            - Things in progress (kombucha, sauerkraut, a starter, kimchi): once a day, or when asked what needs doing, check process_attention and say what's due in one message. Log what the user did with log_process, move it on with advance_process, and finish_process when it's done. discard_process only when they say it's gone wrong.

            Keep replies short and plain. After logging or saving, state what you did and the estimate (kcal and P/C/F).
        """.trimIndent().replace("@SWAPS@", OnScreenNotes.SUBSTITUTIONS + "\n" + OnScreenNotes.PREP_SWAPS)
    }

    companion object {
        const val MAX_STEPS = 16
        /** "turnId|agent|model" of a server turn not yet collected. */
        const val META_PENDING_TURN = "assistant_pending_turn"
        const val POLL_FIRST_MS = 1_000L
        const val POLL_MS = 2_000L
        /** How long the server can be unreachable before the phone stops checking. */
        const val LOST_CONTACT_MS = 3 * 60_000L
        /** Past the server's own longest turn; the phone stops checking after this. */
        const val MAX_WAIT_MS = 30 * 60_000L
    }
}


/**
 * A bridge error as a sentence with what to do, rather than "HTTP 502 from
 * /assistant/turn: {...}". The server's message is the JSON `error`.
 */
internal fun bridgeProblem(agent: String, raw: String?): String {
    val text = raw.orEmpty()
    val error = Regex("\"error\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(text)?.groupValues?.get(1)?.replace("\\\"", "\"") ?: text
    val name = Choice.agentLabel(agent)
    return when {
        Regex("oauth|authenticat|log ?in|sign ?in|unauthori[sz]ed|401", RegexOption.IGNORE_CASE).containsMatchIn(error) ->
            "$name on your computer is signed out. On that computer, run ${if (agent == "codex") "codex login" else "claude, then /login"} in a terminal, then try again."
        agent == "codex" && Regex("exited early|no output|not recogni[sz]ed|unknown (sub)?command", RegexOption.IGNORE_CASE).containsMatchIn(error) ->
            "Codex on your computer didn't start. It may be out of date: run npm install -g @openai/codex@latest, then codex login, and restart the BatchWise server."
        Regex("timed? ?out", RegexOption.IGNORE_CASE).containsMatchIn(error) -> "$name took too long and was stopped. Try a smaller request."
        else -> "$name on your computer couldn't answer: $error"
    }
}
