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

    var serverModel: String
        get() = store.meta("agent_server_model").orEmpty()
        set(v) { store.setMeta("agent_server_model", v.trim()) }

    fun hasKey(kind: ProviderKind) = !store.meta("agent_key_${kind.name}").isNullOrBlank()
    fun key(kind: ProviderKind): String? = store.meta("agent_key_${kind.name}")?.takeIf { it.isNotBlank() }?.let { runCatching { Secrets.decrypt(it) }.getOrNull() }
    fun setKey(kind: ProviderKind, key: String?) = store.setMeta("agent_key_${kind.name}", key?.trim()?.takeIf { it.isNotEmpty() }?.let(Secrets::encrypt) ?: "")

    /** A provider for the current settings, or an explanation of what's missing. */
    fun provider(): Result<ChatProvider> = runCatching {
        val kind = provider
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
    data class User(val text: String, val images: List<String>) : ChatItem
    data class Assistant(val text: String) : ChatItem
    /** A tool the assistant used, with an undo when it changed data. */
    data class Action(val summary: String, val undoId: Long?, val isError: Boolean) : ChatItem
    data class Notice(val text: String) : ChatItem
}

// ---- The server bridge (subscription mode) ----
// TODO(server): POST /api/assistant/turn is specified in BatchWise-notes/CLOUD_HANDOFF_assistant-bridge.md and not built yet.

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
)

@Serializable
data class BridgeAction(val summary: String, val tool: String? = null, val isError: Boolean = false)

@Serializable
data class BridgeTurnResponse(val sessionId: String, val text: String, val actions: List<BridgeAction> = emptyList())

/**
 * One conversation with the assistant, kept for the life of the app process.
 * In API mode the phone runs the tool loop; in server mode the server runs
 * the agent and the phone pulls its changes by syncing.
 */
class AgentSession(
    private val store: Store,
    catalog: io.github.wellnoted.batchwise.data.AppCatalog,
    matching: io.github.wellnoted.batchwise.data.Matching,
    /** Which provider to use; tests pass a scripted one. */
    private val providerFor: (AgentSettings) -> Result<ChatProvider> = { it.provider() },
) {
    val settings = AgentSettings(store)
    private val tools = AgentTools(store, catalog, matching)
    private val history = mutableListOf<Turn>()
    private var bridgeSession: String? = null

    private val _items = MutableStateFlow<List<ChatItem>>(emptyList())
    val items: StateFlow<List<ChatItem>> = _items.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private fun emit(item: ChatItem) {
        _items.value = _items.value + item
    }

    fun clear() {
        history.clear()
        bridgeSession = null
        _items.value = emptyList()
    }

    /** Sends a message (and photos) and runs until the assistant has answered. Blocking: call off the main thread. */
    fun send(text: String, images: List<Part.Image>, thumbnails: List<String>) {
        if (_busy.value) return
        _busy.value = true
        emit(ChatItem.User(text, thumbnails))
        try {
            if (settings.mode == AgentMode.SERVER) sendViaServer(text, images) else sendViaApi(text, images)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Errors too (e.g. a missing class), so a failure always shows up in the chat instead of silently ending the turn.
            android.util.Log.w("BatchWiseAgent", "assistant turn failed", e)
            emit(ChatItem.Notice(e.message?.takeIf { it.isNotBlank() } ?: "Something went wrong (${e::class.simpleName})"))
        } finally {
            _busy.value = false
        }
    }

    private fun sendViaApi(text: String, images: List<Part.Image>) {
        val provider = providerFor(settings).getOrElse { emit(ChatItem.Notice(it.message ?: "Set up the assistant first.")); return }
        val model = settings.model(provider.kind).ifBlank { emit(ChatItem.Notice("Pick a ${provider.kind.label} model in Assistant settings.")); return }
        history += Turn(Role.USER, images + listOfNotNull(text.takeIf { it.isNotBlank() }?.let { Part.Text(it) }))
        repeat(MAX_STEPS) {
            val reply = provider.send(model, systemPrompt(), history, tools.specs)
            history += reply.turn
            reply.turn.parts.filterIsInstance<Part.Text>().map { it.text.trim() }.filter { it.isNotEmpty() }.forEach { emit(ChatItem.Assistant(it)) }
            when (reply.stop) {
                Stop.TOOL_USE -> {
                    val calls = reply.turn.parts.filterIsInstance<Part.ToolCall>()
                    if (calls.isEmpty()) return
                    val results = calls.map { call ->
                        val out = tools.execute(call.name, call.input)
                        emit(ChatItem.Action(out.summary, out.undoId, out.isError))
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

    private fun sendViaServer(text: String, images: List<Part.Image>) {
        val url = store.meta(SyncClient.META_URL)?.takeIf { it.isNotBlank() } ?: error("Connect a BatchWise server first (Profile → Server sync).")
        val token = store.meta(SyncClient.META_TOKEN)?.takeIf { it.isNotBlank() } ?: error("Connect a BatchWise server first (Profile → Server sync).")
        val req = BridgeTurnRequest(
            bridgeSession, settings.serverAgent, settings.serverModel.ifBlank { null }, text,
            images.map { BridgeImage(it.mimeType, it.base64) }, java.time.LocalDate.now().toString(), java.time.ZoneId.systemDefault().id,
        )
        val res = try {
            AppJson.decodeFromString(BridgeTurnResponse.serializer(), HttpTransport(url, token).post("/assistant/turn", AppJson.encodeToString(BridgeTurnRequest.serializer(), req)))
        } catch (e: io.github.wellnoted.batchwise.data.SyncHttpException) {
            throw IllegalStateException(if (e.code == 404) "Your server doesn't have the assistant bridge yet. Use an API key for now." else e.message)
        }
        bridgeSession = res.sessionId
        res.actions.forEach { emit(ChatItem.Action(it.summary, null, it.isError)) }
        if (res.text.isNotBlank()) emit(ChatItem.Assistant(res.text))
        // The agent changed data on the server; bring it here.
        runCatching { SyncClient.configured(store)?.sync() }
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

            Keep replies short and plain. After logging or saving, state what you did and the estimate (kcal and P/C/F).
        """.trimIndent()
    }

    companion object {
        const val MAX_STEPS = 16
    }
}
