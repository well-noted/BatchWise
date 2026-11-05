package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.household.Household
import kotlinx.serialization.Serializable

/**
 * Cooking equipment a household can say it has. A double oven is its own kind, not "two ovens": it is two cavities
 * in one (so two temperatures at once) and the plan says "double oven" when it preheats it.
 */
@Serializable
enum class ApplianceType(val label: String, val hint: String, val max: Int) {
    OVEN("Oven", "A single oven.", 4),
    DOUBLE_OVEN("Double oven", "Two ovens in one: dishes at different temperatures at once, and same-temperature dishes put in staggered.", 3),
    LARGE_BURNER("Large burners", "Stovetop burners big enough for a large pan. No more pans run at once than this.", 8),
    INSTANT_POT("Instant Pot", "An electric pressure cooker. Beans, lentils and grains can cook in it while you do other things.", 4),
    SLOW_COOKER("Slow cooker", "", 4),
    AIR_FRYER("Air fryer", "", 4),
    MICROWAVE("Microwave", "", 3),
}

@Serializable
data class Appliance(val type: ApplianceType, val count: Int = 1)

/** The household's equipment, as the scheduler sees it. Pure functions over the list stored on [Household.appliances]. */
object Appliances {
    fun count(list: List<Appliance>, type: ApplianceType): Int = list.filter { it.type == type }.sumOf { it.count }

    /** [list] with [type] set to [count] (removed at 0). */
    fun with(list: List<Appliance>, type: ApplianceType, count: Int): List<Appliance> {
        val n = count.coerceIn(0, type.max)
        val rest = list.filter { it.type != type }
        return (if (n > 0) rest + Appliance(type, n) else rest).sortedBy { it.type.ordinal }
    }

    /** True once anyone has said what they have. Until then the standard kitchen is assumed. */
    fun isSet(h: Household) = h.appliances.isNotEmpty()
}

/**
 * What prep sessions are timed around. Until the household lists its equipment this is the standard [KitchenSetup]
 * (one oven, four burners); afterwards it is what they listed, so no one is assumed to have more than they said.
 */
fun Household.kitchenSetup(): KitchenSetup {
    val base = KitchenSetup()
    if (appliances.isEmpty()) return base
    fun n(t: ApplianceType) = Appliances.count(appliances, t)
    val ovens = n(ApplianceType.OVEN) + 2 * n(ApplianceType.DOUBLE_OVEN)
    val pots = n(ApplianceType.INSTANT_POT)
    return base.copy(
        // Never zero: a step that needs an oven must have somewhere to go, or the session could never be timed.
        ovens = ovens.coerceAtLeast(1),
        doubleOven = n(ApplianceType.DOUBLE_OVEN) > 0,
        burners = n(ApplianceType.LARGE_BURNER).takeIf { it > 0 } ?: base.burners,
        microwaves = n(ApplianceType.MICROWAVE).coerceAtLeast(1),
        instantPots = pots,
        instantPotBeans = instantPotBeans && pots > 0,
    )
}
