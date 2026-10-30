package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.inventory.BatchShare
import java.time.LocalDate

/** The planned portions that will come out of a cooked batch, each as a share of it. */
object BatchShares {
    /** One planned portion: whose, when, and what to say about it. */
    data class Line(val label: String, val text: String)

    /** Uneaten meals planned from [today] on that are eaten from [item], soonest first. [weight] formats grams in the phone's unit. */
    fun planned(store: Store, catalog: AppCatalog, item: InventoryItem, today: IsoDate, weight: (Double) -> String): List<Line> {
        val recipeId = item.recipeId ?: return emptyList()
        if (item.batch == null && item.together == null) return emptyList()
        val household = store.household() ?: return emptyList()
        val to = IsoDates.plusDays(today, 30)
        val inventory = store.inventory()
        val eaten = store.eaten(today, to)
        val calc = Balance.calculator(store, catalog, household, today)
        return store.planEntries(today, to).filter { (it.source as? MealSource.FromRecipe)?.recipeId == recipeId }.sortedBy { it.date }.flatMap { e ->
            val ep = runCatching { calc.portions(e) }.getOrNull() ?: return@flatMap emptyList()
            e.attendees.mapNotNull { a ->
                if ((e.id to a.personId) in eaten) return@mapNotNull null
                if (BatchShare.itemFor(e, a.personId, inventory)?.id != item.id) return@mapNotNull null
                val share = BatchShare.of(ep, a.personId, item, catalog) ?: return@mapNotNull null
                val day = LocalDate.parse(e.date).dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
                Line("$day ${e.date.takeLast(2).trimStart('0')} · ${household.person(a.personId)?.name ?: a.personId}", share.text(weight))
            }
        }
    }
}
