package io.github.wellnoted.batchwise.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.voice.SpeechToText

/**
 * Speech to text with Android's recognizer, preferring the on-device one (Android 12+) so
 * nothing leaves the phone when it can be helped. Words show in [heard] as they come;
 * [onFinal] gets the whole phrase once the person stops talking. Main thread only.
 */
class SpeechInput(private val context: Context, private val onFinal: (String) -> Unit) : SpeechToText {
    override var listening by mutableStateOf(false)
        private set
    /** What's been heard so far in this go. */
    override var heard by mutableStateOf("")
        private set
    /** Loudness, 0..1, for the listening ring. */
    override var level by mutableFloatStateOf(0f)
        private set
    /** A plain sentence when something went wrong, cleared on the next start. */
    override var problem by mutableStateOf<String?>(null)
        private set

    private var recognizer: SpeechRecognizer? = null
    private var onDevice = false
    private var stopping = false

    override val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context) || onDeviceAvailable()

    private fun onDeviceAvailable() = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    override fun start() {
        problem = null
        if (!available) { problem = NO_RECOGNIZER; return }
        if (listening) return
        heard = ""
        stopping = false
        open(preferOnDevice = true)
    }

    private fun open(preferOnDevice: Boolean) {
        recognizer?.destroy()
        onDevice = preferOnDevice && onDeviceAvailable()
        val r = if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Cooking talk has pauses ("substitute… peppers"): wait a little longer before deciding they've finished.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_800L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
        listening = true
        r.startListening(intent)
    }

    /** Stops listening; what's been heard so far still comes through [onFinal]. */
    override fun stop() {
        if (!listening) return
        stopping = true
        recognizer?.stopListening()
    }

    /** Stops without delivering anything, e.g. when the person starts typing. */
    override fun cancel() {
        stopping = true
        recognizer?.cancel()
        listening = false
        level = 0f
    }

    override fun release() {
        recognizer?.destroy()
        recognizer = null
        listening = false
    }

    private fun words(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { level = 0f }
        override fun onPartialResults(partialResults: Bundle?) { words(partialResults).takeIf { it.isNotBlank() }?.let { heard = it } }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onResults(results: Bundle?) {
            listening = false
            level = 0f
            val text = words(results).ifBlank { heard }
            heard = text
            if (text.isBlank()) problem = NOTHING_HEARD else onFinal(text)
        }

        override fun onError(error: Int) {
            level = 0f
            // The on-device recognizer without this language downloaded: fall back to the regular one.
            if (onDevice && error in LANGUAGE_ERRORS) { open(preferOnDevice = false); return }
            listening = false
            // Stopping by hand before any words gives "client" or "no match": nothing to report then.
            if (stopping && heard.isNotBlank()) { onFinal(heard); return }
            if (stopping && error == SpeechRecognizer.ERROR_CLIENT) return
            problem = speechProblem(error)
        }
    }

    companion object {
        const val NO_RECOGNIZER = "This phone has no speech recognition. Install or turn on Speech Services by Google, or type instead."
        const val NOTHING_HEARD = "Didn't catch anything. Tap the mic and try again."
        const val NO_PERMISSION = "BatchWise needs the microphone to hear you. You can still type."
        /** ERROR_LANGUAGE_NOT_SUPPORTED and ERROR_LANGUAGE_UNAVAILABLE (Android 12). */
        private val LANGUAGE_ERRORS = setOf(12, 13)
    }
}

/** A recognizer error as something to say to the person. */
internal fun speechProblem(error: Int): String = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechInput.NOTHING_HEARD
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechInput.NO_PERMISSION
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER, 11 ->
        "Speech recognition needs a connection on this phone. Check the internet, or type instead."
    SpeechRecognizer.ERROR_AUDIO -> "Couldn't use the microphone. Another app may be using it."
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, 10 -> "The phone's speech service is busy. Try again in a moment."
    12, 13 -> "Speech recognition isn't set up for your language on this phone. Type instead, or add the language in Settings."
    else -> "Speech recognition stopped (error $error). Tap the mic to try again."
}
