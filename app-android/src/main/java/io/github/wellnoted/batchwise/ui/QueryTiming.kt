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

    /** Times one [rememberQuery]. Null when logging is off. */
    fun probe(): Probe? = label()?.let { Probe(it, now()) }

    class Probe(private val label: String, private val shown: Long) {
        private var ran = 0L

        fun loaded(version: Long, first: Boolean, asked: Long) {
            val total = now() - asked
            log("query $label ${if (first) "first" else "rerun"} v=$version ran=${ran}ms waited=${total - ran}ms" + if (first) " sinceShown=${now() - shown}ms" else "")
        }

        fun note(ms: Long) {
            ran = ms
        }
    }

    fun log(message: String) {
        if (on) Log.d(TAG, "${now()} $message")
    }
}

/** Runs [block], noting how long it took when timing is on. */
inline fun <T> QueryTiming.Probe?.time(block: () -> T): T {
    if (this == null) return block()
    val t0 = QueryTiming.now()
    return block().also { note(QueryTiming.now() - t0) }
}
