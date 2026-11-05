package io.github.wellnoted.batchwise.kitchen

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * The sound a finished timer makes. A notification channel's sound follows the phone's ringer mode and
 * does not cut through music or a call, so a timer on a phone in vibrate mode or with headphones playing
 * only buzzed. This plays the alarm tone itself, as an alarm (its own volume, not silenced by vibrate mode,
 * allowed through Do Not Disturb's alarms), after asking for audio focus so whatever is playing pauses or ducks.
 * It repeats until the timer is dismissed or [MAX_MS] passes.
 */
object TimerAlarm {
    const val MAX_MS = 60_000L

    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private var focus: AudioFocusRequest? = null
    private var appContext: Context? = null
    private val stopLater = Runnable { appContext?.let { stop(it) } }

    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    /** The user's alarm tone, else their notification tone, else their ringtone. */
    fun tone(): Uri? = listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_NOTIFICATION, RingtoneManager.TYPE_RINGTONE)
        .firstNotNullOfOrNull { RingtoneManager.getActualDefaultRingtoneUri(null, it) ?: RingtoneManager.getDefaultUri(it) }

    /** Starts ringing. False when the phone has no tone or refused to play it, so the caller can fall back to a notification sound. */
    @Synchronized
    fun start(context: Context): Boolean {
        val app = context.applicationContext
        appContext = app
        if (ringtone?.isPlaying == true) { rearm(); return true }
        return try {
            val audio = app.getSystemService(AudioManager::class.java)
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { }
                .build()
            // Whether or not focus is granted, the alarm rings: a timer must never be silent because music held focus.
            audio.requestAudioFocus(request)
            focus = request
            val r = RingtoneManager.getRingtone(app, tone() ?: return false) ?: return false
            r.audioAttributes = attributes
            if (Build.VERSION.SDK_INT >= 28) r.isLooping = true
            r.play()
            ringtone = r
            rearm()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun rearm() {
        handler.removeCallbacks(stopLater)
        handler.postDelayed(stopLater, MAX_MS)
    }

    @Synchronized
    fun stop(context: Context) {
        handler.removeCallbacks(stopLater)
        runCatching { ringtone?.stop() }
        ringtone = null
        focus?.let { f -> runCatching { context.applicationContext.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(f) } }
        focus = null
    }

    val isRinging: Boolean get() = ringtone?.isPlaying == true
}
