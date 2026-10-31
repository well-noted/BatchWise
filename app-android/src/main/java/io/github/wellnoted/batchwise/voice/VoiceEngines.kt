package io.github.wellnoted.batchwise.voice

import io.github.wellnoted.batchwise.data.Store

/** Turns the person's voice into words. The phone's recognizer is the default; cloud ones plug in behind this. */
interface SpeechToText {
    val listening: Boolean
    /** What's been heard so far in this go. */
    val heard: String
    /** Loudness, 0..1, for the listening glow. */
    val level: Float
    /** A plain sentence when something went wrong, cleared on the next [start]. */
    val problem: String?
    val available: Boolean
    fun start()
    /** Stop listening; what was heard still comes through the final callback. */
    fun stop()
    /** Stop and deliver nothing. */
    fun cancel()
    fun release()
}

/** Reads the assistant's replies aloud. The phone's text to speech is the default. */
interface SpeechOutput {
    fun speak(text: String)
    fun stop()
    fun shutdown()
}

/** Who can do what in speech. Anthropic has no speech models: it is only the text model behind the assistant. */
enum class VoiceVendor(val label: String, val speechToText: Boolean, val textToSpeech: Boolean, val realtime: Boolean) {
    OPENAI("OpenAI", speechToText = true, textToSpeech = true, realtime = true),
    GOOGLE("Google", speechToText = true, textToSpeech = true, realtime = true),
    ANTHROPIC("Anthropic", speechToText = false, textToSpeech = false, realtime = false),
}

enum class VoiceCapability { SPEECH_TO_TEXT, TEXT_TO_SPEECH, REALTIME }

/**
 * What the person chose. Everything but [oldSheet] is an advanced option that is off by
 * default: the phone's own recognizer and voice, no key needed, nothing leaves the phone.
 */
data class VoicePrefs(
    /** Use the old tap-to-open voice sheet instead of press-and-hold. */
    val oldSheet: Boolean = false,
    /** Cloud speech recognition, or null for the phone's. */
    val stt: VoiceVendor? = null,
    /** Cloud voice for replies, or null for the phone's. */
    val tts: VoiceVendor? = null,
    val realtime: Boolean = false,
    val realtimeVendor: VoiceVendor = VoiceVendor.OPENAI,
) {
    companion object {
        private const val OLD_SHEET = "voice_old_sheet"
        private const val STT = "voice_stt"
        private const val TTS = "voice_tts"
        private const val REALTIME = "voice_realtime"

        fun load(store: Store): VoicePrefs {
            fun vendor(key: String, cap: (VoiceVendor) -> Boolean): VoiceVendor? =
                store.meta(key)?.let { v -> VoiceVendor.entries.firstOrNull { it.name == v && cap(it) } }
            val rt = store.meta(REALTIME)
            return VoicePrefs(
                oldSheet = store.meta(OLD_SHEET) == "1",
                stt = vendor(STT) { it.speechToText },
                tts = vendor(TTS) { it.textToSpeech },
                realtime = !rt.isNullOrEmpty(),
                realtimeVendor = VoiceVendor.entries.firstOrNull { it.name == rt && it.realtime } ?: VoiceVendor.OPENAI,
            )
        }

        fun save(store: Store, p: VoicePrefs) {
            store.setMeta(OLD_SHEET, if (p.oldSheet) "1" else "")
            store.setMeta(STT, p.stt?.name.orEmpty())
            store.setMeta(TTS, p.tts?.name.orEmpty())
            store.setMeta(REALTIME, if (p.realtime) p.realtimeVendor.name else "")
        }
    }
}

/** What will actually run: null means the phone's own. [notes] says, in plain words, why a choice isn't in use. */
data class VoiceSelection(
    val stt: VoiceVendor? = null,
    val tts: VoiceVendor? = null,
    val realtime: VoiceVendor? = null,
    val notes: List<String> = emptyList(),
)

object VoiceEngines {
    /**
     * The cloud engines this build can really run. None yet: the choices, keys and plumbing are
     * in place, but until a provider is added here the phone's own recognizer and voice are used.
     */
    val IMPLEMENTED: Set<Pair<VoiceCapability, VoiceVendor>> = emptySet()

    /**
     * A cloud engine is used only when it was chosen, it can do the job, a key is saved and this
     * build implements it. Anything else falls back to the phone's, so the mic always works and
     * nothing is sent anywhere without a key.
     */
    fun resolve(
        prefs: VoicePrefs,
        hasKey: (VoiceVendor) -> Boolean,
        implemented: Set<Pair<VoiceCapability, VoiceVendor>> = IMPLEMENTED,
    ): VoiceSelection {
        val notes = mutableListOf<String>()
        fun pick(label: String, cap: VoiceCapability, chosen: VoiceVendor?): VoiceVendor? {
            if (chosen == null) return null
            return when {
                !hasKey(chosen) -> { notes += "No ${chosen.label} key saved, so $label uses the phone's."; null }
                (cap to chosen) !in implemented -> { notes += "${chosen.label} $label isn't connected in this version, so the phone's is used."; null }
                else -> chosen
            }
        }
        val stt = pick("speech recognition", VoiceCapability.SPEECH_TO_TEXT, prefs.stt)
        val tts = pick("voice", VoiceCapability.TEXT_TO_SPEECH, prefs.tts)
        val rt = if (prefs.realtime) pick("realtime conversation", VoiceCapability.REALTIME, prefs.realtimeVendor) else null
        return VoiceSelection(stt, tts, rt, notes)
    }
}
