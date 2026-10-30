package io.github.wellnoted.batchwise.core.kitchen

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Cooking Mode as the phone's notification shade sees it: one session per
 * recipe (or per prep session), with where the cook has got to. The shade
 * shows it as one ongoing notification; the timers started in it nest under it.
 */
@Serializable
data class CookingSession(
    val key: String,
    val recipeIds: List<String>,
    val from: String? = null,
    val to: String? = null,
    /** The recipe's title, or the titles of a prep session's recipes. */
    val title: String,
    val page: Int = 0,
    val pageCount: Int = 1,
    /** True while Cooking Mode is open on it. After leaving, it stays only while its timers do. */
    val inScreen: Boolean = true,
) {
    companion object {
        /** The same session wherever it is entered from: the recipes (in any order) and, for a prep session, its first day. */
        fun keyOf(recipeIds: List<String>, from: String?): String = recipeIds.sorted().joinToString(",") + (from?.let { "/$it" } ?: "")
    }
}

@Serializable
data class CookingSessions(val sessions: List<CookingSession> = emptyList()) {

    /** Cooking Mode opened (or reopened) on [s]. */
    fun begin(s: CookingSession): CookingSessions =
        copy(sessions = sessions.filterNot { it.key == s.key } + s.copy(inScreen = true))

    /** The cook moved to [page] of [count]. */
    fun step(key: String, page: Int, count: Int): CookingSessions =
        update(key) { it.copy(page = page, pageCount = count) }

    /** Cooking Mode closed. */
    fun leave(key: String): CookingSessions = update(key) { it.copy(inScreen = false) }

    /**
     * Drops what no longer needs a notification: a session that was left and has no timer on [board] any more.
     * One still open, or with a timer running or ringing, stays.
     */
    fun pruned(board: TimerBoard): CookingSessions =
        copy(sessions = sessions.filter { s -> s.inScreen || board.timers.any { it.session == s.key } })

    fun get(key: String): CookingSession? = sessions.firstOrNull { it.key == key }

    fun toJson(): String = JSON.encodeToString(this)

    private fun update(key: String, f: (CookingSession) -> CookingSession) = copy(sessions = sessions.map { if (it.key == key) f(it) else it })

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }
        fun fromJson(json: String?): CookingSessions =
            json?.let { runCatching { JSON.decodeFromString<CookingSessions>(it) }.getOrNull() } ?: CookingSessions()
    }
}
