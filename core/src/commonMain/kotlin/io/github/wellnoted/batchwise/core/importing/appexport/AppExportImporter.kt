package io.github.wellnoted.batchwise.core.importing.appexport

import io.github.wellnoted.batchwise.core.importing.JsonObjectScanner
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.RecipeSource
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

// ---- Wire format of another app's export (see docs/APP_EXPORT_NOTES.md) ----

@Serializable
internal data class ExportNutrition(
    val calories: Double? = null,
    @SerialName("protein_g") val protein: Double? = null,
    @SerialName("fat_g") val fat: Double? = null,
    @SerialName("net_carbs_g") val netCarbs: Double? = null,
    @SerialName("total_carbs_g") val totalCarbs: Double? = null,
    @SerialName("fiber_g") val fiber: Double? = null,
    @SerialName("sodium_mg") val sodium: Double? = null,
    @SerialName("sugar_g") val sugar: Double? = null,
) {
    fun toNutrients() = Nutrients(
        kcal = calories ?: 0.0, proteinG = protein ?: 0.0, fatG = fat ?: 0.0,
        carbsTotalG = totalCarbs ?: ((netCarbs ?: 0.0) + (fiber ?: 0.0)),
        fiberG = fiber ?: 0.0, sugarG = sugar ?: 0.0, sodiumMg = sodium ?: 0.0,
    )
}

@Serializable
internal data class ExportRatio(
    @SerialName("protein_pct") val protein: Double,
    @SerialName("carbs_pct") val carbs: Double,
    @SerialName("fat_pct") val fat: Double,
)

@Serializable
internal data class ExportVariant(
    @SerialName("variant_name") val name: String? = null,
    @SerialName("target_ratio") val ratio: ExportRatio? = null,
)

@Serializable
internal data class ExportIngredient(
    val ingredient: String,
    val quantity: Double? = null,
    val unit: String? = null,
    val prep: String? = null,
)

@Serializable
internal data class ExportRecipe(
    val id: Long,
    val title: String,
    val intro: String? = null,
    @SerialName("prep_time_minutes") val prepMinutes: Int? = null,
    val servings: Double? = null,
    @SerialName("is_freezable") val freezable: Boolean = false,
    @SerialName("is_meal_preppable") val mealPreppable: Boolean = true,
    val image: String? = null,
    @SerialName("nutrition_batch") val batch: ExportNutrition? = null,
    @SerialName("macro_variants") val variants: List<ExportVariant> = emptyList(),
    val ingredients: List<ExportIngredient> = emptyList(),
    val steps: List<String> = emptyList(),
)

// ---- Import ----

data class AppExportOptions(
    /**
     * The other app scales batches to the user's calories, and the export keeps the
     * scaled batch but reports servings as 1. We infer the real yield as
     * batch kcal ÷ (daily kcal × meal share).
     */
    val dailyKcal: Double = 2200.0,
    val mealShare: Double = 0.30,
    val annotateSteps: Boolean = true,
)

data class AppExportReport(
    val recipes: Int,
    val failed: List<String>,
    val truncated: Boolean,
    /** Distinct macro splits seen in variant names, usable as profile presets. */
    val macroPresets: List<MacroProfile>,
)

/** Imports another app's export. Pure: the caller does the I/O and passes text chunks. */
class AppExportImporter(private val options: AppExportOptions = AppExportOptions()) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val scanner = JsonObjectScanner()
    private val failed = mutableListOf<String>()
    private val presets = linkedMapOf<String, MacroProfile>()
    private var count = 0

    /** Feed a chunk of `recipes.json`. Returns the recipes completed by this chunk. */
    fun feed(chunk: CharSequence): List<Recipe> = scanner.feed(chunk).mapNotNull { text ->
        runCatching { convert(json.decodeFromString(ExportRecipe.serializer(), text)) }
            .onFailure { failed += (it.message ?: it::class.simpleName ?: "error").take(200) }
            .getOrNull()
            ?.also { count++ }
    }

    fun finish(): AppExportReport =
        AppExportReport(count, failed.toList(), scanner.finish().truncated, presets.values.toList())

    internal fun convert(m: ExportRecipe): Recipe {
        m.variants.forEach { v ->
            val r = v.ratio ?: return@forEach
            val code = MacroProfile.codeOf(r.protein, r.carbs, r.fat)
            MacroProfile.parseCode(code)?.let { presets.getOrPut(code) { it } }
        }
        val batch = m.batch?.toNutrients()
        val declaredServings = m.servings?.takeIf { it > 0 } ?: 1.0
        val inferred = batch?.kcal?.takeIf { it > 0 && declaredServings == 1.0 }?.let {
            (it / (options.dailyKcal * options.mealShare)).roundToInt().coerceAtLeast(1).toDouble()
        }
        val servings = inferred ?: declaredServings

        return Recipe(
            id = "imp-${m.id}",
            title = m.title.trim(),
            servings = servings,
            servingsInferred = inferred != null,
            intro = m.intro?.trim()?.ifEmpty { null },
            prepMinutes = m.prepMinutes,
            ingredients = m.ingredients.map { i ->
                // A bare number with no unit is a count, e.g. "2" eggs.
                val unit = MeasureUnit.parse(i.unit) ?: if (i.unit.isNullOrBlank() && i.quantity != null) MeasureUnit.ITEM else null
                RecipeIngredient(
                    name = i.ingredient.trim(),
                    quantity = if (unit != null) i.quantity else null,
                    unit = unit,
                    prep = listOfNotNull(
                        i.prep?.trim()?.ifEmpty { null },
                        // Keep an unknown unit visible rather than dropping it silently.
                        if (unit == null && !i.unit.isNullOrBlank()) "${i.quantity ?: ""} ${i.unit}".trim() else null,
                    ).joinToString(", ").ifEmpty { null },
                )
            },
            steps = m.steps.map { Step(it.trim(), if (options.annotateSteps) StepAnnotator.annotate(it) else null) },
            storage = Storage(freezable = m.freezable),
            source = RecipeSource(kind = "app-export", externalId = m.id.toString()),
            imageRef = m.image?.let(::normalizeImagePath),
            declaredNutritionPerServing = batch?.let { it / servings },
            tags = if (m.mealPreppable) setOf("meal-prep") else emptySet(),
        )
    }

    companion object {
        /** `images\recipe_1.jpg` → `images/recipe_1.jpg`. */
        fun normalizeImagePath(p: String) = p.trim().replace('\\', '/').removePrefix("./")
    }
}
