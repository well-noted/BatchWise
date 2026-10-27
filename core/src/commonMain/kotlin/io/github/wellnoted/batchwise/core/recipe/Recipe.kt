package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.inventory.ProcessSpec
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * What an ingredient contributes to the dish. Macro balancing scales roles
 * independently. FLAVOR and FIXED follow the overall portion scale.
 */
@Serializable
enum class Role(val balanceable: Boolean, val defaultBounds: ScaleBounds) {
    PROTEIN(true, ScaleBounds(0.5, 2.0)),
    CARB(true, ScaleBounds(0.25, 2.5)),
    FAT(true, ScaleBounds(0.25, 2.0)),
    VEG(true, ScaleBounds(0.5, 2.0)),
    FLAVOR(false, ScaleBounds(1.0, 1.0)),
    FIXED(false, ScaleBounds(1.0, 1.0)),
}

/** Multiplier bounds relative to the overall portion scale. (1.0, 1.0) means "follow the dish". */
@Serializable
data class ScaleBounds(val min: Double, val max: Double) {
    init {
        require(min in 0.0..max) { "invalid bounds $min..$max" }
    }
}

@Serializable
data class RecipeIngredient(
    /** The display name, as written in the source. */
    val name: String,
    /** A matched [io.github.wellnoted.batchwise.core.food.Food] id, or null until matched. */
    val foodId: String? = null,
    /** Null means unmeasured, e.g. "to taste" or cooking spray. */
    val quantity: Double? = null,
    val unit: MeasureUnit? = null,
    val prep: String? = null,
    val role: Role = Role.FLAVOR,
    /** Overrides [Role.defaultBounds] for this one ingredient. */
    val bounds: ScaleBounds? = null,
    val optional: Boolean = false,
    /** The line exactly as the source wrote it, kept so a bad parse can be fixed. */
    val sourceText: String? = null,
) {
    val effectiveBounds: ScaleBounds get() = bounds ?: role.defaultBounds
}

@Serializable
data class Step(
    val text: String,
    val annotation: io.github.wellnoted.batchwise.core.steps.StepAnnotation? = null,
)

@Serializable
data class Storage(
    val freezable: Boolean = false,
    val fridgeDays: Int? = null,
    val freezerDays: Int? = null,
    val reheat: String? = null,
)

@Serializable
data class RecipeSource(
    val kind: String, // "manual", "url", another app's export (AppExportImporter.SOURCE_KIND), "agent", "batchwise-json", ...
    val url: String? = null,
    val externalId: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Recipe(
    override val id: String,
    override val title: String,
    /** The number of servings the listed quantities make. */
    val servings: Double,
    val ingredients: List<RecipeIngredient>,
    val steps: List<Step> = emptyList(),
    val intro: String? = null,
    val version: Int = 1,
    /** Set when this recipe is a fork or variation of another. */
    override val parentId: String? = null,
    override val tags: Set<String> = emptySet(),
    val prepMinutes: Int? = null,
    val storage: Storage = Storage(),
    val source: RecipeSource = RecipeSource("manual"),
    val imageRef: String? = null,
    /** Nutrition stated by the source, kept to cross-check against computed values. Never used for scaling. */
    val declaredNutritionPerServing: Nutrients? = null,
    /** True when [servings] was guessed during import and should be confirmed. */
    val servingsInferred: Boolean = false,
    /**
     * Set when making this recipe starts something that takes days or weeks
     * (kombucha, sauerkraut): starting it makes a batch with these stages
     * instead of a meal. See [io.github.wellnoted.batchwise.core.inventory.Processes].
     */
    val process: ProcessSpec? = null,
    /**
     * Drinks that go with it, saved once someone picks them (see
     * [Change.SetRecipePairings][io.github.wellnoted.batchwise.core.state.Change.SetRecipePairings]).
     * Left out of the JSON when there are none, so recipes without pairings
     * look the same to apps that don't know about them.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val pairings: List<DrinkPairing> = emptyList(),
    /**
     * Prepped in bulk (the default) or made fresh each time it's eaten (see
     * [PrepStyle], changed with
     * [Change.SetRecipePrep][io.github.wellnoted.batchwise.core.state.Change.SetRecipePrep]).
     * Left out of the JSON when [PrepStyle.BULK], so other recipes look the
     * same to apps that don't know about it.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val prep: PrepStyle = PrepStyle.BULK,
) : RecipeRef {
    init {
        require(servings > 0) { "servings must be positive" }
    }

    /** Creates a fork that keeps a link to this recipe. */
    fun fork(newId: String, title: String = this.title, edit: (Recipe) -> Recipe = { it }): Recipe =
        edit(copy(id = newId, title = title, parentId = id, version = 1))
}
