package io.github.wellnoted.batchwise.core.people

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CalorieWorkoutTest {
    @Test
    fun worksOutCaloriesFromTheBodyAndTheGoal() {
        // Mifflin–St Jeor: 10*80 + 6.25*180 - 5*40 + 5 = 1730, x1.55 = 2681.5.
        val (body, kcal) = CalorieWorkout.workOut(Sex.MALE, 180.0, 80.0, 40, ActivityLevel.MODERATE, Goal.MAINTAIN)!!
        assertEquals(2682, kcal)
        assertEquals(80.0, body.weightKg)
        assertEquals(2145, CalorieWorkout.workOut(Sex.MALE, 180.0, 80.0, 40, ActivityLevel.MODERATE, Goal.LOSE)!!.second)
    }

    @Test
    fun nothingWhileANumberIsMissingOrOutOfRange() {
        assertNull(CalorieWorkout.workOut(Sex.FEMALE, null, 60.0, 30, ActivityLevel.LIGHT, Goal.MAINTAIN))
        assertNull(CalorieWorkout.workOut(Sex.FEMALE, 165.0, 60.0, 11, ActivityLevel.LIGHT, Goal.MAINTAIN))
        assertNull(CalorieWorkout.workOut(Sex.FEMALE, 300.0, 60.0, 30, ActivityLevel.LIGHT, Goal.MAINTAIN))
    }

    @Test
    fun aSavedGoalMatchesByName() {
        assertEquals(Goal.LOSE_SLOW, CalorieWorkout.goalFor(Goal("Lose slowly", -0.1)))
        assertEquals(Goal.MAINTAIN, CalorieWorkout.goalFor(null))
    }
}
