package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.IsoDates
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// ---- What the server sends (server/PlanDays.kt, BatchWiseService.kt) ----

@Serializable
data class OccasionView(val id: String, val label: String)

@Serializable
data class PortionLine(val index: Int, val name: String, val text: String, val recorded: Boolean = false)

@Serializable
data class PortionView(
    val personId: String,
    val servings: Double = 1.0,
    val targetKcal: Double? = null,
    val kcal: Double? = null,
    val proteinG: Double? = null,
    val carbsG: Double? = null,
    val fatG: Double? = null,
    val mode: String = "",
    val lines: List<PortionLine> = emptyList(),
    val balancing: String? = null,
    val share: Double? = null,
)

@Serializable
data class MealView(
    val entryId: String,
    val occasionId: String,
    val kind: String,
    val title: String,
    val recipeId: String? = null,
    val image: String? = null,
    val people: List<String>,
    val eatenBy: List<String> = emptyList(),
    val cookedOn: String? = null,
    val note: String? = null,
    val portions: List<PortionView> = emptyList(),
    val kcal: Double? = null,
)

@Serializable
data class PersonDayView(
    val personId: String,
    val name: String,
    val targetKcal: Double? = null,
    val plannedKcal: Double,
    val eatenKcal: Double,
    val proteinG: Double = 0.0,
    val carbsG: Double = 0.0,
    val fatG: Double = 0.0,
    val occasions: List<OccasionView> = emptyList(),
)

@Serializable
data class PlanDayView(val date: String, val meals: List<MealView>, val people: List<PersonDayView>)

@Serializable
data class PlanDaysView(val from: String, val to: String, val today: String, val days: List<PlanDayView>)

/** A recipe from `search_recipes`. */
@Serializable
data class DishSummary(val id: String, val title: String, val category: String = "", val prepMinutes: Int? = null, val prep: String = "bulk")

@Serializable
data class RecipeChoice(val id: String, val title: String)

@Serializable
data class PlanChunk(
    val occasion: String,
    val days: List<String>,
    val people: List<String>,
    val recipeId: String,
    val title: String,
    val alternatives: List<RecipeChoice> = emptyList(),
    val fresh: Boolean = false,
)

@Serializable
data class PlanPreview(val chunks: List<PlanChunk>, val notes: List<String> = emptyList(), val entries: Int = 0, val status: String)

// ---- Dates ----

object Week {
    /** 0 for Monday … 6 for Sunday. 1970-01-01 was a Thursday. */
    fun weekday(date: String): Int = ((IsoDates.daysBetween("1970-01-01", date) % 7 + 7) % 7 + 3) % 7

    fun monday(date: String): String = IsoDates.plusDays(date, -weekday(date))

    fun days(monday: String): List<String> = (0..6).map { IsoDates.plusDays(monday, it) }

    private val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** "Mon 3 Nov". */
    fun label(date: String): String = "${names[weekday(date)]} ${date.substring(8).trimStart('0')} ${months[date.substring(5, 7).toInt() - 1]}"
}

// ---- The plan screen's state ----

/**
 * The Week and Day screens' data and actions. Every change goes through the
 * same tools the agents use (`set_meal`, `move_meal`, …), so the browser gets
 * their checks and behaviour, and is recorded as this browser's change.
 */
class PlanModel(private val api: BatchWiseApi, today: String, private val trip: () -> String? = { null }) {
    var today by mutableStateOf(today)
        private set
    var monday by mutableStateOf(Week.monday(today))
        private set
    var selected by mutableStateOf(today)
    var week: PlanDaysView? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    val selectedDay: PlanDayView? get() = week?.days?.firstOrNull { it.date == selected }

    suspend fun load() {
        try {
            val days = Week.days(monday)
            val view = api.days(days.first(), days.last(), trip())
            week = view
            today = view.today
        } catch (e: ApiException) {
            if (e.status == 401) throw e
            error = e.message
        }
    }

    suspend fun goToWeek(offset: Int) {
        monday = IsoDates.plusDays(monday, 7 * offset)
        if (selected !in Week.days(monday)) selected = if (today in Week.days(monday)) today else monday
        load()
    }

    suspend fun select(date: String) {
        selected = date
        if (date !in Week.days(monday)) {
            monday = Week.monday(date)
            load()
        }
    }

    /** Runs a tool that changes the plan, then reloads. Returns false (with [error] set) when it was refused. */
    suspend fun change(tool: String, args: JsonObject): Boolean {
        busy = true
        return try {
            api.tool(tool, args)
            error = null
            load()
            true
        } catch (e: ApiException) {
            if (e.status == 401) throw e
            error = e.message
            false
        } catch (e: CancellationException) {
            throw e
        } finally {
            busy = false
        }
    }

    suspend fun addRecipe(date: String, occasion: String, people: List<String>, recipeId: String) =
        change("set_meal", buildJsonObject { put("date", date); put("occasion", occasion); strings("people", people); put("recipe_id", recipeId) })

    suspend fun addOutside(date: String, occasion: String, people: List<String>, name: String, kcal: Double?) =
        change("set_meal", buildJsonObject {
            put("date", date); put("occasion", occasion); strings("people", people); put("external_name", name)
            kcal?.let { put("kcal", it) }
        })

    suspend fun move(entryId: String, occasion: String, date: String) =
        change("move_meal", buildJsonObject { put("entry_id", entryId); put("occasion", occasion); put("date", date) })

    suspend fun remove(entryId: String) = change("remove_meal", buildJsonObject { put("entry_id", entryId) })

    /**
     * Records that a planned meal was cooked: its ingredients come out of the kitchen and portions for
     * later days are boxed as leftovers (frozen when they'd outlast the fridge), as on the phone.
     */
    suspend fun cooked(entryId: String) = change("record_cooking", buildJsonObject { strings("entry_ids", listOf(entryId)) })

    suspend fun eaten(entryId: String, personId: String, on: Boolean) =
        change("mark_eaten", buildJsonObject { put("entry_id", entryId); strings("people", listOf(personId)); put("eaten", on) })

    /** "Had more or less": [scale] times their portion, or a fixed [share] of the whole recipe (0 goes back). */
    suspend fun portion(entryId: String, personId: String, scale: Double? = null, share: Double? = null) =
        change("set_portion", buildJsonObject {
            put("entry_id", entryId); put("person", personId)
            scale?.let { put("scale", it) }
            share?.let { put("share", it) }
        })

    suspend fun search(query: String): List<DishSummary> = try {
        val r = api.tool("search_recipes", buildJsonObject { put("query", query); put("limit", 30) })
        WebJson.decodeFromJsonElement(ListSerializer(DishSummary.serializer()), r)
    } catch (e: ApiException) {
        if (e.status == 401) throw e
        error = e.message
        emptyList()
    }

    /** A create-plan request for [days] and [occasions], everyone in [people] at each, cooked once per [perCook] days. */
    fun planRequest(days: List<String>, occasions: List<String>, people: List<String>, perCook: Int, seed: Int, apply: Boolean) = buildJsonObject {
        strings("days", days)
        strings("occasions", occasions)
        putJsonObject("people") { people.forEach { p -> putJsonArray(p) { occasions.forEach { add(JsonPrimitive(it)) } } } }
        put("portions_per_cook", perCook)
        put("seed", seed)
        put("apply", apply)
    }

    suspend fun createPlan(request: JsonObject): PlanPreview? = try {
        val r = api.tool("create_plan", request)
        WebJson.decodeFromJsonElement(PlanPreview.serializer(), r).also { if (it.status != "preview") load() }
    } catch (e: ApiException) {
        if (e.status == 401) throw e
        error = e.message
        null
    }

    /** Puts [recipeId] on every day of an applied chunk. */
    suspend fun swapChunk(chunk: PlanChunk, recipeId: String) = change("swap_plan_chunk", buildJsonObject {
        strings("days", chunk.days); put("occasion", chunk.occasion); strings("people", chunk.people); put("recipe_id", recipeId)
    })

    /** Whether a change to [keys] (from the live feed) touches what's on screen. */
    fun touchedBy(keys: List<String>, truncated: Boolean): Boolean =
        truncated || keys.any { it.startsWith("plan:") || it.startsWith("person:") || it.startsWith("recipe:") || it.startsWith("eaten:") || it.startsWith("inventory:") }
}

private fun kotlinx.serialization.json.JsonObjectBuilder.strings(key: String, values: List<String>) =
    put(key, JsonArray(values.map { JsonPrimitive(it) }))

/** A tool result's `result`. */
internal fun JsonElement.result(): JsonElement = jsonObject["result"] ?: this

internal fun JsonElement.str(key: String): String? = (this as? JsonObject)?.get(key)?.jsonPrimitive?.content
