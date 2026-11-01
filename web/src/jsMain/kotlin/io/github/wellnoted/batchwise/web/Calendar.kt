package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.IsoDates
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

/** A calendar feed as the server lists it. [url] is only there right after it's made. */
@Serializable
data class CalendarFeed(val id: String, val name: String, val personId: String? = null, val createdAt: String, val createdBy: String, val url: String? = null)

/** Exporting the plan to calendar apps: a one-off `.ics` download, or a subscribed feed link. */
class CalendarModel(private val api: BatchWiseApi) {
    var feeds: List<CalendarFeed> by mutableStateOf(emptyList())
        private set

    /** The feed just made: its link is shown once. */
    var created: CalendarFeed? by mutableStateOf(null)
        private set

    var error: String? by mutableStateOf(null)
        private set

    suspend fun load() = guard { feeds = api.calendarFeeds() }

    suspend fun create(name: String, personId: String?) = guard {
        created = api.createCalendarFeed(name.trim().ifEmpty { "Meal plan" }, personId)
        feeds = api.calendarFeeds()
    }

    suspend fun revoke(id: String) = guard {
        api.revokeCalendarFeed(id)
        if (created?.id == id) created = null
        feeds = api.calendarFeeds()
    }

    fun dismissCreated() {
        created = null
    }

    private suspend fun guard(block: suspend () -> Unit) {
        try {
            block()
            error = null
        } catch (e: ApiException) {
            if (e.status == 401) throw e
            error = e.message
        } catch (e: CancellationException) {
            throw e
        }
    }

    companion object {
        /** The download link for [weeks] weeks from [monday], for everyone or [personId]. */
        fun downloadUrl(monday: String, weeks: Int, personId: String?): String =
            "/api/calendar.ics?from=$monday&to=${IsoDates.plusDays(monday, 7 * weeks - 1)}" + (personId?.let { "&person=${BatchWiseApi.enc(it)}" } ?: "")
    }
}
