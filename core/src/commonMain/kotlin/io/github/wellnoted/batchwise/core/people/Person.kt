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
) {
    init {
        require(body != null || kcalOverride != null) { "person needs a body or an explicit kcal target" }
    }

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

object Imperial {
    fun lbToKg(lb: Double) = lb * 0.45359237
    fun feetInchesToCm(feet: Int, inches: Double) = (feet * 12 + inches) * 2.54
}
