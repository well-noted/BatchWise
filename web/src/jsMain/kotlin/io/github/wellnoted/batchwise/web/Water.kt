package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// ---- What the server sends (server Water.kt WaterView, BatchWiseService DrinksView) ----

@Serializable
data class WaterDay(
    val personId: String,
    val date: String,
    val on: Boolean,
    val totalMl: Long,
    val goalMl: Long,
    val metric: String,
    val imperial: String,
    val addsMl: List<Long> = emptyList(),
    val glassMl: Long,
    val bottleMl: Long,
)

@Serializable
data class DrinkCard(
    val id: String,
    val date: String,
    val occasionId: String? = null,
    val onItsOwn: Boolean = false,
    val name: String,
    val alcoholic: Boolean = false,
    val kcalPerDrink: Double = 0.0,
    val people: List<String> = emptyList(),
    val counts: Map<String, Double> = emptyMap(),
)

@Serializable
data class DrinkTotal(val date: String, val personId: String, val drinks: Double, val kcal: Double, val alcoholG: Double = 0.0, val standardDrinks: Double = 0.0)

@Serializable
data class DrinksDay(val drinks: List<DrinkCard> = emptyList(), val totals: List<DrinkTotal> = emptyList())

/**
 * Water and drinks for one day, under the Day view as on the phone. Each
 * person's water is theirs (a glass or a bottle of their own size); a drink is
 * one person's own, with how many they had.
 */
class WaterModel(private val api: BatchWiseApi) {
    var date: String? by mutableStateOf(null)
        private set
    var water: Map<String, WaterDay> by mutableStateOf(emptyMap())
        private set
    var drinks: DrinksDay? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
    var busy by mutableStateOf(false)
        private set

    private var people: List<String> = emptyList()

    suspend fun load(date: String, people: List<String>) {
        this.date = date
        this.people = people
        guard {
            water = people.associateWith { id ->
                WebJson.decodeFromJsonElement(WaterDay.serializer(), api.tool("get_water", buildJsonObject { put("person", id); put("date", date) }))
            }
            drinks = WebJson.decodeFromJsonElement(DrinksDay.serializer(), api.tool("get_drinks", buildJsonObject { put("from", date) }))
        }
    }

    private suspend fun guard(block: suspend () -> Unit): Boolean = try {
        block()
        error = null
        true
    } catch (e: ApiException) {
        if (e.status == 401) throw e
        error = e.message
        false
    } catch (e: CancellationException) {
        throw e
    }

    private suspend fun act(block: suspend () -> Unit): Boolean {
        val d = date ?: return false
        busy = true
        val ok = guard(block)
        busy = false
        if (ok) load(d, people)
        return ok
    }

    /** A glass or a bottle of [personId]'s own size. */
    suspend fun addWater(personId: String, container: String) = act {
        api.tool("log_water", buildJsonObject { put("person", personId); put("date", date!!); put("container", container) })
    }

    suspend fun removeLastWater(personId: String) = act {
        api.tool("log_water", buildJsonObject { put("person", personId); put("date", date!!); put("remove_last", true) })
    }

    /** [count] 0 takes them off it; the drink leaves the plan when nobody's left. */
    suspend fun setCount(d: DrinkCard, personId: String, count: Double) = act {
        api.tool("set_drink_count", buildJsonObject { put("drink_id", d.id); put("person", personId); put("count", count.coerceAtLeast(0.0)) })
    }

    suspend fun removeDrink(d: DrinkCard) = act { api.tool("remove_drink", buildJsonObject { put("drink_id", d.id) }) }

    /** A drink on its own for [personId]: a name and its calories, with ABV and size for one with alcohol. */
    suspend fun addDrink(personId: String, name: String, kcal: Double?, abv: Double?, servingMl: Double?) = act {
        api.tool("add_drink", buildJsonObject {
            put("date", date!!)
            put("person", personId)
            put("name", name.trim())
            kcal?.let { put("kcal", it) }
            abv?.let { put("abv", it) }
            servingMl?.let { put("serving_ml", it) }
        })
    }
}
