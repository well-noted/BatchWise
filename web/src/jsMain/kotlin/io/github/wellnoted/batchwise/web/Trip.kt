package io.github.wellnoted.batchwise.web

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips

/*
 * Travel mode in the browser. Someone whose travel mode is on plans, shops and cooks with their party, away
 * from the household (core Trips). Everything on screen follows the person this browser is signed in as; a
 * browser signed in for the whole household sees the household at home.
 */

/** The trip the signed-in person is on, or null at home (and for a browser signed in for the whole household). */
internal fun WebMe.tripIn(h: Household): String? = personId?.let { Trips.tripOf(h, it) }

/** [this] with only the people [tripId]'s plan is for: the household's members at home, or the trip's party. */
/**
 * Each person keeps the avatar they have in the whole household: default avatars go by place among the members, so
 * leaving people out would hand them someone else's.
 */
internal fun Household.scopedTo(tripId: String?): Household =
    copy(people = Trips.people(this, PlanScope.of(tripId)).map { it.copy(avatar = io.github.wellnoted.batchwise.core.people.Avatars.of(this, it.id)) })

/** The household as this person's screens show it: their party on a trip, else the members at home. */
internal fun Household.shownTo(me: WebMe): Household = scopedTo(me.tripIn(this))
