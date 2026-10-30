package io.github.wellnoted.batchwise.core.kitchen

/** An ongoing "timer running" notification: the phone counts down to [endsAtMs] by itself. */
data class RunningNotification(val timerId: String, val title: String, val text: String, val endsAtMs: Long)

/** The shared header shown when more than one timer has a notification. */
data class TimerGroupSummary(val title: String, val text: String)

/**
 * What the notification shade should show for a [TimerBoard]: pure, so the
 * phone only has to post it. A timer that has run out but whose alarm hasn't
 * been handled yet keeps whatever is showing; the alert replaces it.
 */
data class TimerNotificationPlan(
    /** Timers still counting down, each with an ongoing notification. */
    val running: List<RunningNotification>,
    /** Every timer that may have a notification; anything else showing is stale and should be cleared. */
    val keepIds: Set<String>,
    /** Set when two or more timers are listed; null otherwise. */
    val summary: TimerGroupSummary?,
)

object TimerNotifications {
    fun plan(board: TimerBoard, now: Long): TimerNotificationPlan {
        val running = board.timers
            .filter { !it.notified && !it.isRinging(now) }
            .sortedBy { it.endsAtMs }
            .map { RunningNotification(it.id, it.label, it.detail, it.endsAtMs) }
        val summary = if (board.timers.size >= 2) {
            val labels = board.timers.sortedBy { it.endsAtMs }.map { it.label }.distinct().joinToString(", ")
            TimerGroupSummary("${board.timers.size} timers", labels)
        } else null
        return TimerNotificationPlan(running, board.timers.map { it.id }.toSet(), summary)
    }

    /** The title of the alert when a timer has run out. */
    fun doneTitle(timer: KitchenTimer): String = "${timer.label}: timer done"
}
