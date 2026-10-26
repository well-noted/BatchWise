package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.recipe.Recipe
import kotlinx.serialization.Serializable

@Serializable
enum class CheckReason {
    /** Past its use-by date (given or estimated): still good, or gone? */
    PAST_USE_BY,

    /** Open for a while: how much is left? */
    OPENED_A_WHILE,

    /** Nobody has said it's there for a while: still have it? */
    NOT_SEEN,
}

/** One question for an inventory check, for an agent to ask or the app to show. */
@Serializable
data class CheckQuestion(
    val itemId: String,
    val name: String,
    val reason: CheckReason,
    val question: String,
    /** Days since anyone confirmed it (or since it was added). */
    val daysSince: Int? = null,
    /** Days past its use-by, for [CheckReason.PAST_USE_BY]. */
    val daysPast: Int? = null,
)

/**
 * A short, periodic inventory check: the few questions worth asking so the
 * inventory stays true without anyone recounting the kitchen. Nothing is ever
 * assumed used up; the check asks instead.
 */
object InventoryCheck {
    /** How long an item goes unconfirmed before it's worth asking about, by place. */
    fun staleDays(location: StorageLocation): Int = when (location) {
        StorageLocation.FRIDGE -> 7
        StorageLocation.FREEZER -> 60
        StorageLocation.PANTRY, StorageLocation.OTHER -> 30
    }

    /** Open this long, it's worth asking how much is left. */
    const val OPENED_DAYS = 14

    /**
     * Up to [limit] questions, most pressing first: things past their use-by,
     * then long-opened ones, then what nobody has confirmed in a while (oldest
     * first). Out-of-stock items and batches still being made aren't asked about.
     */
    fun questions(
        items: List<InventoryItem>,
        catalog: FoodCatalog,
        recipe: (String) -> Recipe? = { null },
        today: IsoDate,
        limit: Int = 8,
    ): List<CheckQuestion> {
        // Batches being made have their own checks (Processes.attention).
        val out = items.filter { it.level != StockLevel.OUT && !it.processActive }.mapNotNull { item ->
            val food = item.foodId?.let(catalog::food)
            val useBy = ShelfLife.useBy(item, food, item.recipeId?.let(recipe))
            val left = useBy.daysLeft(today)
            val seen = item.checked ?: item.added
            val since = seen?.let { IsoDates.daysBetween(it, today) }
            val what = item.name
            when {
                left != null && left < 0 -> CheckQuestion(
                    item.id, what, CheckReason.PAST_USE_BY,
                    if (useBy.estimated) "Is the ${what.lowercase()} still good? It's probably past its best (about ${-left} day${if (left == -1) "" else "s"})."
                    else "The ${what.lowercase()} was to be used by ${useBy.date}. Still good, or has it gone?",
                    since, -left,
                )
                item.level == StockLevel.OPENED && item.opened != null && IsoDates.daysBetween(item.opened, today) >= OPENED_DAYS &&
                    (since == null || since >= OPENED_DAYS) -> CheckQuestion(
                    item.id, what, CheckReason.OPENED_A_WHILE,
                    "How much ${what.lowercase()} is left: plenty, running low, or none?", since,
                )
                since == null || since >= staleDays(item.location) -> CheckQuestion(
                    item.id, what, CheckReason.NOT_SEEN,
                    "Do you still have the ${what.lowercase()}" + (item.quantity?.let { q -> " (${InventoryStock.fmt(q.amount)} ${q.unit.symbol})" } ?: "") + "?",
                    since,
                )
                else -> null
            }
        }
        return out.sortedWith(
            compareBy<CheckQuestion> { it.reason.ordinal }
                .thenByDescending { it.daysPast ?: 0 }
                .thenByDescending { it.daysSince ?: Int.MAX_VALUE },
        ).take(limit.coerceAtLeast(1))
    }
}
