package io.github.wellnoted.batchwise.server.web

import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.server.PlanShoppingList
import kotlinx.serialization.Serializable

/** A shopping list flattened for API clients and agents: store → section → readable lines. */
@Serializable
data class ShoppingListView(
    val stores: Map<String, Map<String, List<Line>>>,
    val coveredByInventory: List<String>,
    val problems: List<String>,
    /** Staples kept at home, never bought. */
    val onHand: List<String> = emptyList(),
) {
    @Serializable
    data class Line(
        val key: String,
        val name: String,
        val need: String?,
        val neededGrams: Double?,
        val buy: String?,
        val sku: String?,
        val pantryCheck: Boolean,
    )

    companion object {
        fun of(result: PlanShoppingList) = ShoppingListView(
            stores = result.list.grouped().mapValues { (_, sections) ->
                sections.mapValues { (_, items) ->
                    items.map { i ->
                        Line(
                            key = i.key, name = i.name,
                            need = i.needed?.let(AmountFormat::format),
                            neededGrams = i.neededGrams,
                            buy = i.product?.let { p -> "${i.packages ?: 1} × ${p.name}" },
                            sku = i.product?.sku,
                            pantryCheck = i.pantryCheck,
                        )
                    }
                }
            },
            coveredByInventory = result.list.coveredByInventory,
            problems = result.problems.map { it.toString() },
            onHand = result.list.onHand,
        )
    }
}
