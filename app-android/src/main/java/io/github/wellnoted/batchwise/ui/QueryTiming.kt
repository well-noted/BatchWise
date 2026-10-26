package io.github.wellnoted.batchwise.ui

import android.os.SystemClock
import android.util.Log

/**
 * Timing logs for screen loads, off unless turned on with
 * `adb shell setprop log.tag.BWPerf DEBUG` (then restart the app).
 * Each line carries uptime milliseconds so a tab tap and the screen's
 * first content can be lined up.
 */
object QueryTiming {
    const val TAG = "BWPerf"

    val on: Boolean = runCatching { Log.isLoggable(TAG, Log.DEBUG) }.getOrDefault(false)

    /** Where a query was declared, e.g. "RecipesHome.kt:60". Null when logging is off. */
    fun label(): String? {
        if (!on) return null
        val frame = Throwable().stackTrace.firstOrNull { it.fileName != null && it.fileName != "Common.kt" && it.fileName != "QueryTiming.kt" }
        return frame?.let { "${it.fileName}:${it.lineNumber}" } ?: "?"
    }

    fun now(): Long = SystemClock.uptimeMillis()

    fun log(message: String) {
        if (on) Log.d(TAG, "${now()} $message")
    }
}
