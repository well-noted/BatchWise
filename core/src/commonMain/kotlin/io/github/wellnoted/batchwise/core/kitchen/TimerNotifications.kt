package io.github.wellnoted.batchwise.core.kitchen

/** An ongoing "timer running" notification for a timer that belongs to no cooking session: the phone counts down to [endsAtMs] by itself. */
data class RunningNotification(
    val timerId: String,
    /** What the timer is for, short ("Knead the dough"). */
    val title: String,
    /** The recipe it came from. */
    val text: String,
    val endsAtMs: Long,
    val group: String = TimerNotifications.KITCHEN_GROUP,
)

/** The header for timers that belong to no cooking session, shown when there are two or more. */
data class TimerGroupSummary(val title: String, val text: String, val group: String = TimerNotifications.KITCHEN_GROUP)

/** One timer's line inside its recipe's notification: what it is for, and either a countdown to [endsAtMs] or "done". */
data class SessionTimerRow(val timerId: String, val what: String, val endsAtMs: Long, val done: Boolean)

/**
 * The single ongoing notification for one cooking session (a recipe, or a
 * prep session's recipes): titled with the recipe, saying which step, and
 * listing its timers as rows with their own controls. One notification
 * rather than a group, so the nesting under the recipe doesn't depend on how
 * the phone's notification shade stacks groups.
 */
data class SessionNotification(
    val key: String,
    val title: String,
    val text: String,
    /** The timers to list, running ones soonest first, then finished ones. At most [TimerNotifications.MAX_ROWS]. */
    val rows: List<SessionTimerRow>,
    /** How many more timers there are than rows. */
    val more: Int,
)

/**
 * One recipe's timers inside a prep session that cooks several: its own ongoing notification, titled with the recipe,
 * that sits under the session's. [id] is unique per session and recipe.
 */
data class RecipeTimersNotification(
    val id: String,
    val sessionKey: String,
    val recipe: String,
    val text: String,
    val rows: List<SessionTimerRow>,
    val more: Int,
)

/**
 * What the notification shade should show for a [TimerBoard] and the
 * [CookingSessions]: pure, so the phone only has to post it. A timer that has
 * run out but whose alarm hasn't been handled yet keeps whatever is showing;
 * the alert replaces it.
 */
data class TimerNotificationPlan(
    /** Loose timers (none of a live cooking session's) still counting down, each with an ongoing notification. */
    val running: List<RunningNotification>,
    /** Every timer that may have a notification; anything else showing is stale and should be cleared. */
    val keepIds: Set<String>,
    /** Set when two or more timers sit outside any cooking session; null otherwise. */
    val summary: TimerGroupSummary?,
    /** One per cooking session that is open or still has timers. */
    val sessions: List<SessionNotification> = emptyList(),
    /** For a timer in a live cooking session, that session's key, so its alert can lead back to it. */
    val sessionOf: Map<String, String> = emptyMap(),
    /**
     * When a session's timers belong to more than one recipe, one notification per recipe, so a prep session
     * doesn't pile every recipe's timers into one list. Such a session's own notification then lists no rows.
     */
    val recipes: List<RecipeTimersNotification> = emptyList(),
) {
    val keepSessionKeys: Set<String> get() = sessions.map { it.key }.toSet()
    val keepRecipeIds: Set<String> get() = recipes.map { it.id }.toSet()
}

object TimerNotifications {
    const val KITCHEN_GROUP = "kitchen_timers"
    const val MAX_ROWS = 4

    /** What a timer is for, short enough for a title: the first sentence of its step, or its label when the step is blank. */
    fun what(timer: KitchenTimer, max: Int = 40): String {
        val text = timer.detail.trim().replace(Regex("""\s+"""), " ")
        val end = text.indices.firstOrNull { text[it] in ".!?;:" && text.getOrNull(it + 1) == ' ' } ?: text.length
        val first = text.substring(0, end).trimEnd('.', '!', '?', ';', ':', ',')
        val s = first.ifBlank { timer.label }
        return if (s.length <= max) s else s.take(max - 1).trimEnd() + "…"
    }

    fun plan(board: TimerBoard, now: Long, cooking: CookingSessions = CookingSessions()): TimerNotificationPlan {
        val live = cooking.pruned(board).sessions.associateBy { it.key }
        // A timer whose session is gone (or was never recorded) is just a kitchen timer.
        fun sessionOf(t: KitchenTimer) = t.session?.takeIf { it in live }
        val loose = board.timers.filter { sessionOf(it) == null }
        val running = loose
            .filter { !it.notified && !it.isRinging(now) }
            .sortedBy { it.endsAtMs }
            .map { RunningNotification(it.id, what(it), it.label, it.endsAtMs) }
        val summary = if (loose.size >= 2) {
            TimerGroupSummary("${loose.size} timers", loose.sortedBy { it.endsAtMs }.map { it.label }.distinct().joinToString(", "))
        } else null
        val recipeNotes = mutableListOf<RecipeTimersNotification>()
        fun rowOf(it: KitchenTimer) = SessionTimerRow(it.id, what(it), it.endsAtMs, it.notified || it.isRinging(now))
        fun count(n: Int) = "$n timer" + if (n > 1) "s" else ""
        val sessions = live.values.map { s ->
            val mine = board.timers.filter { it.session == s.key }
                .sortedWith(compareBy({ it.notified || it.isRinging(now) }, { it.endsAtMs }))
            val n = mine.size
            val text = "Step ${s.page + 1} of ${s.pageCount}" + if (n > 0) " · ${count(n)}" else ""
            val byRecipe = mine.groupBy { it.label }
            if (byRecipe.size > 1) {
                // A timer's label is its recipe: each recipe gets its own notification, soonest-finishing recipe first.
                byRecipe.forEach { (recipe, ts) ->
                    recipeNotes += RecipeTimersNotification(
                        s.key + "|" + recipe, s.key, recipe, count(ts.size), ts.take(MAX_ROWS).map(::rowOf), (ts.size - MAX_ROWS).coerceAtLeast(0),
                    )
                }
                SessionNotification(s.key, s.title, text, emptyList(), 0)
            } else SessionNotification(s.key, s.title, text, mine.take(MAX_ROWS).map(::rowOf), (n - MAX_ROWS).coerceAtLeast(0))
        }
        val sessionOfTimer = board.timers.mapNotNull { t -> sessionOf(t)?.let { t.id to it } }.toMap()
        return TimerNotificationPlan(running, board.timers.map { it.id }.toSet(), summary, sessions, sessionOfTimer, recipeNotes)
    }

    /** The title of the alert when a timer has run out. */
    fun doneTitle(timer: KitchenTimer): String = "Done: ${what(timer)}"
}
