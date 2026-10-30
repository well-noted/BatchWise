package io.github.wellnoted.batchwise.core.kitchen

/** An ongoing "timer running" notification: the phone counts down to [endsAtMs] by itself. */
data class RunningNotification(
    val timerId: String,
    val title: String,
    val text: String,
    val endsAtMs: Long,
    /** The notification group it sits in: its cooking session's, or the general kitchen timers one. */
    val group: String = TimerNotifications.KITCHEN_GROUP,
    /** The cooking session to return to when tapped, if it has a live one. */
    val sessionKey: String? = null,
)

/** The header for timers that belong to no cooking session, shown when there are two or more. */
data class TimerGroupSummary(val title: String, val text: String, val group: String = TimerNotifications.KITCHEN_GROUP)

/** The ongoing notification for one cooking session; it is also the header of the timers started in it. */
data class SessionNotification(val key: String, val title: String, val text: String, val group: String)

/**
 * What the notification shade should show for a [TimerBoard] and the
 * [CookingSessions]: pure, so the phone only has to post it. A timer that has
 * run out but whose alarm hasn't been handled yet keeps whatever is showing;
 * the alert replaces it.
 */
data class TimerNotificationPlan(
    /** Timers still counting down, each with an ongoing notification. */
    val running: List<RunningNotification>,
    /** Every timer that may have a notification; anything else showing is stale and should be cleared. */
    val keepIds: Set<String>,
    /** Set when two or more timers sit outside any cooking session; null otherwise. */
    val summary: TimerGroupSummary?,
    /** One per cooking session that is open or still has timers. */
    val sessions: List<SessionNotification> = emptyList(),
    /** Which group each listed timer belongs in, so a finished alert nests like its countdown did. */
    val groupOf: Map<String, String> = emptyMap(),
) {
    val keepSessionKeys: Set<String> get() = sessions.map { it.key }.toSet()
}

object TimerNotifications {
    const val KITCHEN_GROUP = "kitchen_timers"

    fun sessionGroup(key: String) = "cook:$key"

    fun plan(board: TimerBoard, now: Long, cooking: CookingSessions = CookingSessions()): TimerNotificationPlan {
        val live = cooking.pruned(board).sessions.associateBy { it.key }
        // A timer whose session is gone (or was never recorded) is just a kitchen timer.
        fun groupOf(t: KitchenTimer) = t.session?.takeIf { it in live }?.let(::sessionGroup) ?: KITCHEN_GROUP
        fun sessionOf(t: KitchenTimer) = t.session?.takeIf { it in live }
        val running = board.timers
            .filter { !it.notified && !it.isRinging(now) }
            .sortedBy { it.endsAtMs }
            .map { RunningNotification(it.id, it.label, it.detail, it.endsAtMs, groupOf(it), sessionOf(it)) }
        val loose = board.timers.filter { sessionOf(it) == null }
        val summary = if (loose.size >= 2) {
            TimerGroupSummary("${loose.size} timers", loose.sortedBy { it.endsAtMs }.map { it.label }.distinct().joinToString(", "))
        } else null
        val sessions = live.values.map { s ->
            val n = board.timers.count { it.session == s.key }
            val text = "Step ${s.page + 1} of ${s.pageCount}" + if (n > 0) " · $n timer" + (if (n > 1) "s" else "") else ""
            SessionNotification(s.key, s.title, text, sessionGroup(s.key))
        }
        return TimerNotificationPlan(running, board.timers.map { it.id }.toSet(), summary, sessions, board.timers.associate { it.id to groupOf(it) })
    }

    /** The title of the alert when a timer has run out. */
    fun doneTitle(timer: KitchenTimer): String = "${timer.label}: timer done"
}
