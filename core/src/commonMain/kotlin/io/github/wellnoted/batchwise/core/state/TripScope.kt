package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips

/**
 * This snapshot with only the meals [scope] sees in its plan (see [Trips.inScope]). What thaw reminders,
 * prep prompts and cooking sessions are worked out from, so a household's don't include meals eaten
 * on a trip, and a trip's don't include the household's. The same snapshot when nobody is away.
 */
fun Snapshot.inScope(scope: PlanScope): Snapshot {
    val noTrips = data.plan.none { it.tripId != null } && Trips.travelers(data.household).isEmpty()
    if (noTrips && scope == PlanScope.Home) return this
    return copy(data = data.copy(plan = Trips.inScope(data.household, data.plan, scope)))
}
