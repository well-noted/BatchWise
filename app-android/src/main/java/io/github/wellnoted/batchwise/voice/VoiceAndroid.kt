package io.github.wellnoted.batchwise.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import io.github.wellnoted.batchwise.agent.AgentSettings
import io.github.wellnoted.batchwise.agent.ProviderKind
import io.github.wellnoted.batchwise.agent.Secrets
import io.github.wellnoted.batchwise.data.Store
import io.github.wellnoted.batchwise.ui.SpeechInput

/**
 * Keys for cloud voice, kept encrypted with the same phone-bound keystore key as the assistant's
 * keys. Never logged or shown again once saved. A voice key that isn't set falls back to the
 * assistant's key from the same company, so one key can do both.
 */
class VoiceKeys(private val store: Store, private val assistant: AgentSettings) {
    private fun slot(v: VoiceVendor) = "voice_key_${v.name}"

    private fun assistantKind(v: VoiceVendor): ProviderKind? = when (v) {
        VoiceVendor.OPENAI -> ProviderKind.OPENAI
        VoiceVendor.GOOGLE -> ProviderKind.GEMINI
        VoiceVendor.ANTHROPIC -> ProviderKind.CLAUDE
    }

    fun hasOwn(v: VoiceVendor) = !store.meta(slot(v)).isNullOrBlank()
    fun has(v: VoiceVendor) = v.speechToText && (hasOwn(v) || assistantKind(v)?.let(assistant::hasKey) == true)

    /** For the cloud engines only; null when none is saved. */
    fun key(v: VoiceVendor): String? =
        store.meta(slot(v))?.takeIf { it.isNotBlank() }?.let { runCatching { Secrets.decrypt(it) }.getOrNull() }
            ?: assistantKind(v)?.let(assistant::key)

    fun set(v: VoiceVendor, key: String?) =
        store.setMeta(slot(v), key?.trim()?.takeIf { it.isNotEmpty() }?.let(Secrets::encrypt).orEmpty())
}

/** The phone's own text to speech, started on first use. */
class AndroidTts(private val context: Context) : SpeechOutput {
    private var engine: TextToSpeech? = null
    private var ready = false
    private var queued: String? = null

    override fun speak(text: String) {
        if (text.isBlank()) return
        if (ready) { engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply"); return }
        queued = text
        if (engine == null) engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ready = true
                queued?.let { engine?.speak(it, TextToSpeech.QUEUE_FLUSH, null, "reply") }
            }
            queued = null
        }
    }

    override fun stop() { queued = null; engine?.stop() }

    override fun shutdown() { engine?.shutdown(); engine = null; ready = false; queued = null }
}

/**
 * A cloud engine whose connection isn't written yet. It exists so a provider has one place to
 * land: it makes no network calls and says so if it is ever selected.
 */
class UnconnectedSpeechToText(private val vendor: VoiceVendor) : SpeechToText {
    override val listening = false
    override val heard = ""
    override val level = 0f
    override val problem: String get() = "${vendor.label} speech recognition isn't connected in this version."
    override val available = false
    override fun start() {}
    override fun stop() {}
    override fun cancel() {}
    override fun release() {}
}

class UnconnectedSpeechOutput(private val vendor: VoiceVendor) : SpeechOutput {
    override fun speak(text: String) {}
    override fun stop() {}
    override fun shutdown() {}
}

/** Builds the engines the current settings select. Cloud engines are added to [VoiceEngines.IMPLEMENTED] and here together. */
object VoiceFactory {
    fun selection(store: Store, assistant: AgentSettings): VoiceSelection {
        val keys = VoiceKeys(store, assistant)
        return VoiceEngines.resolve(VoicePrefs.load(store), keys::has)
    }

    fun speechToText(context: Context, selection: VoiceSelection, onFinal: (String) -> Unit): SpeechToText =
        when (val v = selection.stt) {
            null -> SpeechInput(context, onFinal)
            else -> UnconnectedSpeechToText(v)
        }

    fun speechOutput(context: Context, selection: VoiceSelection): SpeechOutput =
        when (val v = selection.tts) {
            null -> AndroidTts(context)
            else -> UnconnectedSpeechOutput(v)
        }
}
