package io.github.wellnoted.batchwise.core.people

import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.household.WaterSettings
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.macros.MacroTarget
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
enum class Sex { MALE, FEMALE, UNSPECIFIED }

@Serializable
enum class ActivityLevel(val multiplier: Double) {
    SEDENTARY(1.2), LIGHT(1.375), MODERATE(1.55), ACTIVE(1.725), VERY_ACTIVE(1.9),
}

@Serializable
data class Body(
    val sex: Sex,
    val heightCm: Double,
    val weightKg: Double,
    val ageYears: Int = 35,
    val activity: ActivityLevel = ActivityLevel.LIGHT,
)

/** The daily kcal adjustment applied on top of maintenance, e.g. -0.2 for a 20% deficit. */
@Serializable
data class Goal(val name: String, val adjustment: Double) {
    companion object {
        val LOSE = Goal("Lose", -0.20)
        val LOSE_SLOW = Goal("Lose slowly", -0.10)
        val MAINTAIN = Goal("Maintain", 0.0)
        val GAIN = Goal("Gain", 0.10)
    }
}

@Serializable
enum class PersonKind {
    /** A household member with a full profile. */
    MEMBER,

    /** A saved non-household person who's reused across meals. */
    FRIEND,

    /** A one-off quick add. */
    GUEST,
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Person(
    val id: String,
    val name: String,
    val kind: PersonKind = PersonKind.MEMBER,
    val body: Body? = null,
    val goal: Goal = Goal.MAINTAIN,
    /** An explicit daily kcal value. Overrides the estimate from [body]. */
    val kcalOverride: Double? = null,
    val macroProfile: MacroProfile = MacroProfile.BALANCED,
    val restrictions: List<Restriction> = emptyList(),
    /** A child: never offered alcohol, whatever their restrictions say. Left out of the JSON when false. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val child: Boolean = false,
    /**
     * Calorie balancing: a day over or under target evens out over the coming
     * days ([io.github.wellnoted.batchwise.core.planning.Balancing]). Off
     * unless the person turns it on. Left out of the JSON while it's the default.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val balancing: BalanceSettings = BalanceSettings(),
    /** Water tracking: on, with a goal and two containers ([WaterSettings]). Left out of the JSON while it's the default. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val water: WaterSettings = WaterSettings(),
    /** The emoji they picked ([Avatars.CHOICES]), the same on every device; null until they pick. Left out of the JSON while null. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val avatar: String? = null,
    /**
     * The trip this person is on, or null at home. For a household member it is their travel mode: set while
     * it's on, so they and everyone sharing the id plan, shop and cook apart from the household
     * ([io.github.wellnoted.batchwise.core.household.Trips]). For a guest or friend it's the trip they're
     * travelling in. Only that person's own record changes when a member turns travel on or off. Left out
     * of the JSON while null, so older apps see no change.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val tripId: String? = null,
) {
    init {
        require(body != null || kcalOverride != null) { "person needs a body or an explicit kcal target" }
    }

    /** Travel mode is on (a member), or this guest or friend is on a trip. */
    val onTrip: Boolean get() = tripId != null

    /** True for a child, or when a restriction rules out alcohol (No alcohol, Halal). Drinks with alcohol are never suggested or planned for them. */
    val avoidsAlcohol: Boolean get() = child || restrictions.any { FoodTrait.ALCOHOL in it.rule.forbidden }

    fun dailyKcal(): Double = kcalOverride ?: suggestedKcal()!!

    /** The daily calories worked out from [body] and [goal], or null without a body. */
    fun suggestedKcal(): Double? = body?.let { EnergyEstimator.tdee(it) * (1 + goal.adjustment) }

    fun dailyTarget(): MacroTarget = macroProfile.target(dailyKcal(), body?.weightKg)

    companion object {
        /** Quick-add a guest from the bare minimum. No account is needed. */
        fun quickGuest(
            id: String,
            name: String,
            sex: Sex,
            heightCm: Double,
            weightKg: Double,
            ageYears: Int = 35,
            activity: ActivityLevel = ActivityLevel.LIGHT,
            macroProfile: MacroProfile = MacroProfile.BALANCED,
        ) = Person(
            id = id, name = name, kind = PersonKind.GUEST,
            body = Body(sex, heightCm, weightKg, ageYears, activity), macroProfile = macroProfile,
        )
    }
}

object EnergyEstimator {
    /** Mifflin–St Jeor BMR. UNSPECIFIED uses the midpoint of the two sex constants. */
    fun bmr(b: Body): Double {
        val base = 10 * b.weightKg + 6.25 * b.heightCm - 5 * b.ageYears
        return base + when (b.sex) {
            Sex.MALE -> 5.0
            Sex.FEMALE -> -161.0
            Sex.UNSPECIFIED -> -78.0
        }
    }

    fun tdee(b: Body): Double = bmr(b) * b.activity.multiplier
}

/**
 * "Work out my calories", shared by the phone and the browser: daily calories
 * from height, weight, age, sex and activity, adjusted for a goal. The result
 * is a starting number a person can still change by hand.
 */
object CalorieWorkout {
    /** How activity levels are put to people, in order. */
    val activityWords = listOf(
        ActivityLevel.SEDENTARY to "Mostly sitting, little exercise",
        ActivityLevel.LIGHT to "Light exercise 1 to 3 days a week",
        ActivityLevel.MODERATE to "Exercise 3 to 5 days a week",
        ActivityLevel.ACTIVE to "Hard exercise 6 or 7 days a week",
        ActivityLevel.VERY_ACTIVE to "A physical job, or training twice a day",
    )

    /** The goals offered, with their labels. */
    val goals = listOf(Goal.LOSE to "Lose weight", Goal.LOSE_SLOW to "Lose slowly", Goal.MAINTAIN to "Stay the same", Goal.GAIN to "Gain")

    /** The offered goal with [goal]'s name, so an older saved goal still matches; [Goal.MAINTAIN] when none does. */
    fun goalFor(goal: Goal?): Goal = goal?.let { g -> goals.firstOrNull { it.first.name == g.name }?.first } ?: Goal.MAINTAIN

    /**
     * The body and the daily calories, rounded, or null while a number is
     * missing or out of range (height 90 to 250 cm, weight 25 to 350 kg, age 12 to 110).
     */
    fun workOut(sex: Sex, heightCm: Double?, weightKg: Double?, ageYears: Int?, activity: ActivityLevel, goal: Goal): Pair<Body, Int>? {
        if (heightCm == null || heightCm !in 90.0..250.0 || weightKg == null || weightKg !in 25.0..350.0 || ageYears == null || ageYears !in 12..110) return null
        val b = Body(sex, heightCm, weightKg, ageYears, activity)
        return b to (EnergyEstimator.tdee(b) * (1 + goal.adjustment)).roundToInt()
    }
}

object Imperial {
    fun lbToKg(lb: Double) = lb * 0.45359237
    fun feetInchesToCm(feet: Int, inches: Double) = (feet * 12 + inches) * 2.54
}
