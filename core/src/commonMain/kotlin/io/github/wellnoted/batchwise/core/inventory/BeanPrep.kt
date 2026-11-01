package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.roundToLong

/** What state a bean line is in: from a can, already cooked, or dry. A line that doesn't say is treated as cooked. */
enum class BeanForm { CANNED, COOKED, DRIED }

/**
 * A kind of dried bean and how it behaves in an Instant Pot. Times are typical figures for a 6 qt pot, not promises:
 * [cookUnsoakedMinutes] is the pressure-cook time straight from dry (no soak), which is how the household cooks;
 * [soakHours] and [cookSoakedMinutes] are for those who soak first.
 * [yield] is cooked weight per dry weight.
 */
data class BeanType(
    val id: String,
    val label: String,
    val soakHours: Int,
    val cookSoakedMinutes: Int,
    val cookUnsoakedMinutes: Int,
    val yield: Double,
)

object BeanTypes {
    val CHICKPEA = BeanType("chickpea", "chickpeas", soakHours = 12, cookSoakedMinutes = 15, cookUnsoakedMinutes = 40, yield = 2.2)
    val BLACK = BeanType("black", "black beans", soakHours = 8, cookSoakedMinutes = 8, cookUnsoakedMinutes = 28, yield = 2.3)
    val KIDNEY = BeanType("kidney", "kidney beans", soakHours = 12, cookSoakedMinutes = 10, cookUnsoakedMinutes = 32, yield = 2.3)
    val PINTO = BeanType("pinto", "pinto beans", soakHours = 8, cookSoakedMinutes = 8, cookUnsoakedMinutes = 35, yield = 2.3)
    val WHITE = BeanType("white", "white beans", soakHours = 8, cookSoakedMinutes = 10, cookUnsoakedMinutes = 35, yield = 2.3)
    val LIMA = BeanType("lima", "lima beans", soakHours = 8, cookSoakedMinutes = 6, cookUnsoakedMinutes = 30, yield = 2.2)

    /** A bean no type was named for. */
    val GENERIC = BeanType("beans", "beans", soakHours = 8, cookSoakedMinutes = 10, cookUnsoakedMinutes = 38, yield = 2.3)

    /** Those a recipe can name, in the order they're looked for. */
    val ALL = listOf(CHICKPEA, BLACK, PINTO, LIMA, WHITE, KIDNEY, GENERIC)

    private val words = mapOf(
        CHICKPEA to setOf("chickpea", "chickpeas", "garbanzo", "garbanzos"),
        BLACK to setOf("black"),
        PINTO to setOf("pinto"),
        LIMA to setOf("lima"),
        WHITE to setOf("white", "cannellini", "navy", "haricot", "northern"),
        KIDNEY to setOf("kidney"),
    )

    /** The type for an id or a name ("black", "Black beans", "chickpeas"), or null. */
    fun of(text: String): BeanType? {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return null
        ALL.firstOrNull { it.id == t || it.label == t }?.let { return it }
        val tokens = tokens(t)
        return words.entries.firstOrNull { (_, w) -> tokens.any { it in w } }?.key
            ?: GENERIC.takeIf { tokens.any { it == "bean" || it == "beans" } }
    }

    internal fun tokens(text: String): List<String> = text.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
}

/** A line of a recipe, or a food, that is a bean. */
data class BeanKind(val type: BeanType, val form: BeanForm?)

object Beans {
    private val beanWords = setOf("bean", "beans", "chickpea", "chickpeas", "garbanzo", "garbanzos")
    private val notBeans = setOf(
        "green", "string", "snap", "sprout", "sprouts", "coffee", "vanilla", "jelly", "paste", "sauce", "refried", "baked", "soup",
        "dip", "hummus", "flour", "pod", "pods", "eyed", "soy", "soybean", "soybeans", "edamame", "cocoa", "cacao", "wax", "mung", "adzuki",
    )

    /** What bean [text] names and in what form, or null when it isn't a bean we cook ("green beans", "refried beans", "vanilla bean"). */
    fun parse(text: String): BeanKind? {
        val tokens = BeanTypes.tokens(text)
        if (tokens.none { it in beanWords } || tokens.any { it in notBeans }) return null
        val type = BeanTypes.of(text) ?: return null
        val form = when {
            tokens.any { it in setOf("canned", "can", "tinned", "tin") } -> BeanForm.CANNED
            tokens.any { it in setOf("cooked", "boiled") } -> BeanForm.COOKED
            tokens.any { it in setOf("dry", "dried", "raw", "uncooked") } -> BeanForm.DRIED
            else -> null
        }
        return BeanKind(type, form)
    }

    /** [parse] for a line: its food's name wins, then the line's own words and unit (a "can" is canned). */
    fun kind(foodName: String?, ingredientName: String, unit: MeasureUnit? = null): BeanKind? {
        val f = foodName?.let(::parse)
        val i = parse(ingredientName)
        val base = f ?: i ?: return null
        val form = f?.form ?: i?.form ?: BeanForm.CANNED.takeIf { unit == MeasureUnit.CAN }
        return BeanKind(base.type, form)
    }

    /** Cooked grams in a drained can. */
    const val CAN_GRAMS = 250.0

    private const val COOKED_G_PER_ML = 170.0 / 236.6
    private const val DRY_G_PER_ML = 190.0 / 236.6

    /** Cooked grams of [q] of a bean line: dry amounts are scaled up by the type's yield. Null when it can't be weighed. */
    fun cookedGrams(q: Quantity, food: Food?, kind: BeanKind): Double? {
        val dried = kind.form == BeanForm.DRIED
        val grams = food?.grams(q) ?: when {
            q.unit.dimension == Dimension.MASS -> q.amount * q.unit.toBase
            q.unit == MeasureUnit.CAN -> q.amount * CAN_GRAMS
            q.unit.dimension == Dimension.VOLUME -> q.amount * q.unit.toBase * (if (dried) DRY_G_PER_ML else COOKED_G_PER_ML)
            else -> null
        } ?: return null
        return if (dried) grams * kind.type.yield else grams
    }

    /** "1.2 kg" or "2.6 lb" for [grams] in [system]. */
    fun weightText(grams: Double, system: UnitSystem): String = when (system) {
        UnitSystem.METRIC -> if (grams >= 1000) "${one(grams / 1000)} kg" else "${(grams / 5).roundToLong() * 5} g"
        UnitSystem.US -> {
            val oz = grams / MeasureUnit.OZ.toBase
            if (oz >= 16) "${one(oz / 16)} lb" else "${one(oz)} oz"
        }
    }

    private fun one(x: Double): String {
        val tenths = (x * 10).roundToLong()
        return if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
    }
}

/**
 * The Instant Pot process for dried beans, with times for a bean type. Straight from dry by default: a pressure cook,
 * a pressure release and a cool-and-box. An overnight soak is an option, off unless asked for.
 */
object BeanPrep {
    const val TEMPLATE = "cook-dried-beans"
    const val SOAK = "Soak"
    const val COOK = "Pressure cook"
    const val RELEASE = "Pressure release"
    const val BOX = "Cool and box"

    /** Cooked beans keep this long in the fridge. */
    const val FRIDGE_DAYS = 5

    /** Minutes for the pot to come up to pressure once it is filled and sealed. */
    const val PRESSURE_UP_MINUTES = 10

    /** Natural release, in minutes, unless someone sets another. */
    const val DEFAULT_RELEASE_MINUTES = 20

    /** A small allowance on top of the cook and release, in minutes. */
    const val BUFFER_MINUTES = 5

    /**
     * The template for [type]: pressure-cook from dry for the type's typical Instant Pot time, then [releaseMinutes] of
     * natural release, then cool and box. With [soak], a soak stage comes first and the cook is shorter. The cool and
     * box has no hours: beans are usable as soon as the pressure is down, so it isn't part of the lead time.
     */
    fun spec(type: BeanType, soak: Boolean = false, releaseMinutes: Int = DEFAULT_RELEASE_MINUTES): ProcessSpec {
        require(releaseMinutes in 0..60) { "release_minutes is 0 to 60" }
        val minutes = if (soak) type.cookSoakedMinutes else type.cookUnsoakedMinutes
        val stages = buildList {
            if (soak) {
                add(
                    ProcessStage(
                        SOAK, minDays = 1, maxDays = 2, location = StorageLocation.OTHER, hours = type.soakHours.toDouble(), optional = true,
                        action = "Drain and rinse them, then pressure-cook",
                        instructions = "Cover with plenty of cold water (they swell to about double) and leave ${type.soakHours} hours or overnight.",
                    ),
                )
            }
            add(
                ProcessStage(
                    COOK, minDays = 0, maxDays = 1, location = StorageLocation.OTHER, hours = (PRESSURE_UP_MINUTES + minutes) / 60.0,
                    action = "Let the pressure come down by itself",
                    instructions = "Instant Pot: dried beans and water to cover by 2.5 cm (1 in), a pinch of salt, no more than half full. " +
                        "High pressure about $minutes minutes (typical for ${type.label}${if (soak) ", soaked" else " from dry"}; yours may differ). Best done before you start the recipe.",
                ),
            )
            add(
                ProcessStage(
                    RELEASE, minDays = 0, maxDays = 1, location = StorageLocation.OTHER, hours = releaseMinutes / 60.0,
                    action = "Cool and box them",
                    instructions = "Natural release, about $releaseMinutes minutes, then open the lid.",
                ),
            )
            add(
                ProcessStage(
                    BOX, minDays = 0, maxDays = 1, location = StorageLocation.FRIDGE,
                    action = "Weigh them and say how much, then finish",
                    instructions = "Cool in their liquid, drain, and box in meal-sized portions. Fridge for $FRIDGE_DAYS days, or freeze the rest. Nothing is counted until you say how much you got.",
                ),
            )
        }
        return ProcessSpec(
            kind = "cooked beans", template = TEMPLATE, keepDays = FRIDGE_DAYS, finishLocation = StorageLocation.FRIDGE, stages = stages,
            description = "Dried beans cooked in the Instant Pot straight from dry (typical times by bean type), a natural pressure release, then cool and box. " +
                "An overnight soak is optional. About ${BeanTypes.GENERIC.yield}× the dry weight comes out.",
        )
    }

    /** Minutes from starting to beans you can use: the cook, the release and a small buffer (plus any soak). */
    fun leadMinutes(type: BeanType, soak: Boolean, releaseMinutes: Int): Long =
        (spec(type, soak, releaseMinutes).leadHours() * 60).roundToLong() + BUFFER_MINUTES

    /** The note kept on a started batch: what went in and about what to expect, so a lead time and a cover can be worked out later. */
    fun note(type: BeanType, dryGrams: Double?, soak: Boolean): String = buildString {
        append(type.label.replaceFirstChar { it.uppercase() })
        if (dryGrams != null) append(": ${dryGrams.roundToLong()} g dry, about ${(dryGrams * type.yield).roundToLong()} g cooked expected")
        append(if (soak) " (soaked first)" else " (no soak)")
    }

    private val expected = Regex("""about (\d+) g cooked expected""")

    /** The cooked grams a started batch is expected to make, from [note]. Null when it isn't known. */
    fun expectedCookedGrams(item: InventoryItem): Double? =
        item.process?.notes?.let { expected.find(it)?.groupValues?.get(1)?.toDoubleOrNull() }

    /** Dry grams that make [cookedGrams] of [type] cooked, rounded up to the nearest 25 g. */
    fun dryFor(type: BeanType, cookedGrams: Double): Double = ceil(cookedGrams / type.yield / 25.0) * 25.0
}

/** Whether a prep item needs starting now, soon, or later. */
@Serializable
enum class PrepStatus {
    /** The start time has passed and the meal hasn't. */
    @SerialName("overdue") OVERDUE,

    /** Starts within the next 24 hours. */
    @SerialName("due_soon") DUE_SOON,

    @SerialName("upcoming") UPCOMING,
}

/** A meal an upcoming prep item is for. */
@Serializable
data class PrepMeal(
    @SerialName("entry_id") val entryId: String,
    @SerialName("recipe_id") val recipeId: String,
    @SerialName("recipe_name") val recipeTitle: String,
    val date: IsoDate,
    @SerialName("occasion") val occasionId: String,
    /** Cooked beans this meal needs, in grams. */
    @SerialName("cooked_grams") val cookedGrams: Double,
)

/** The start_process call that begins an item. */
@Serializable
data class StartCall(
    val tool: String = "start_process",
    val template: String,
    @SerialName("bean_type") val beanType: String,
    /** Dry weight in grams. */
    val amount: Double,
    val unit: String = "G",
    val soak: Boolean,
    @SerialName("release_minutes") val releaseMinutes: Int = BeanPrep.DEFAULT_RELEASE_MINUTES,
    val name: String,
)

/**
 * Prep to do ahead for a planned meal. Worked out fresh from the plan, the inventory and the process templates
 * ([UpcomingPrep.compute]); nothing is stored, so it goes away when the plan changes or the beans are cooked.
 */
@Serializable
data class UpcomingPrepItem(
    val kind: String = "cook_beans",
    @SerialName("process_template_id") val processTemplateId: String = BeanPrep.TEMPLATE,
    @SerialName("bean_type") val beanType: String,
    @SerialName("bean_label") val beanLabel: String,
    @SerialName("for_recipe_id") val forRecipeId: String,
    @SerialName("for_recipe_name") val forRecipeTitle: String,
    @SerialName("meal_date") val mealDate: IsoDate,
    @SerialName("occasion") val occasionId: String,
    /** yyyy-MM-ddTHH:mm: when the meal is. */
    @SerialName("meal_at") val mealAt: String,
    /** yyyy-MM-ddTHH:mm: when the beans must be ready: when the recipe starts cooking (the meal's time less the recipe's own time). */
    @SerialName("needed_by") val neededBy: String,
    /** yyyy-MM-ddTHH:mm: when to start so they are: needed_by less the pressure cook, the release and a small buffer (and any soak). */
    @SerialName("start_by") val startBy: String,
    val status: PrepStatus,
    /** Cooked beans needed in all (this meal and [alsoFor]), grams. */
    @SerialName("needed_cooked_grams") val neededCookedGrams: Double,
    /** Dry beans to start with, grams. */
    @SerialName("dry_grams") val dryGrams: Double,
    val soak: Boolean,
    /** Hours from starting to ready: any soak, the pressure cook, the release and a small buffer. */
    @SerialName("lead_hours") val leadHours: Double,
    @SerialName("release_minutes") val releaseMinutes: Int = BeanPrep.DEFAULT_RELEASE_MINUTES,
    /** Later meals in the next few days the same batch covers. */
    @SerialName("also_for") val alsoFor: List<PrepMeal> = emptyList(),
    /** Cooked beans already at home that count toward the meal, grams. */
    @SerialName("at_home_grams") val atHomeGrams: Double = 0.0,
    val start: StartCall,
) {
    /** One sentence for people and agents, in [system]'s units. */
    fun reason(system: UnitSystem): String {
        val more = if (alsoFor.isEmpty()) "" else " (and ${alsoFor.joinToString { "${it.recipeTitle} ${it.date}" }})"
        return "$forRecipeTitle on $mealDate $occasionId needs about ${Beans.weightText(neededCookedGrams, system)} cooked $beanLabel$more, ready when you start the recipe at ${neededBy.takeLast(5)}: " +
            "start ${if (soak) "the soak" else "the pressure cook"} with ${Beans.weightText(dryGrams, system)} dry by ${startBy.replace('T', ' ')}"
    }
}

/**
 * Lead-time warnings: a planned meal whose recipe needs beans, with no cooked beans at home to cover it, gets an item
 * saying when to start cooking them. Only for households that prefer homemade beans ([Household.homemadeBeans]).
 */
object UpcomingPrep {
    const val COOK_BEANS = "cook_beans"

    /** A batch of cooked beans also covers meals this many days after the first. */
    private const val BATCH_DAYS = BeanPrep.FRIDGE_DAYS - 1

    /** Soaking overnight and starting at 3 am aren't the same: a start time between these hours moves to the evening before. */
    private const val QUIET_FROM = 22 * 60
    private const val QUIET_TO = 7 * 60
    private const val EVENING = 21 * 60

    private const val DUE_SOON_MINUTES = 24 * 60L

    /** Minutes a recipe takes when it doesn't say, as the thaw plan assumes. */
    const val DEFAULT_RECIPE_MINUTES = 60

    /** A bean line in a plan: this meal needs [cookedGrams] of [type]. */
    data class Need(
        val entry: PlanEntry, val recipeId: String, val recipeTitle: String, val type: BeanType, val cookedGrams: Double, val canned: Boolean,
        /** Minutes between starting the recipe and eating it (its own prep and cook time), so the beans are ready when it starts. */
        val recipeMinutes: Int = DEFAULT_RECIPE_MINUTES,
    )

    /** Bean stock at home, ready to eat. [useBy] is when it goes off; null if unknown. */
    data class BeanStock(val type: BeanType, val grams: Double, val useBy: IsoDate? = null, val inProgress: Boolean = false)

    /** Who covers what, the earliest meals first. */
    data class Covered(val need: Need, val fromStock: Double) {
        val toCook: Double get() = (need.cookedGrams - fromStock).coerceAtLeast(0.0)
    }

    /**
     * The bean needs in [entries]: [demands] (from the plan calculator, with sourceRef the entry id) whose food or
     * words are beans, summed per meal and bean type. Lines that can't be weighed are left out.
     */
    fun needs(
        entries: List<PlanEntry>,
        demands: List<Demand>,
        recipeIdOf: (PlanEntry) -> String?,
        recipeTitle: (String) -> String?,
        catalog: FoodCatalog,
        /** A recipe's own prep and cook time in minutes, when it has one. */
        recipeMinutes: (String) -> Int? = { null },
    ): List<Need> {
        val byEntry = entries.associateBy { it.id }
        return demands.mapNotNull { d ->
            val entry = byEntry[d.sourceRef] ?: return@mapNotNull null
            val q = d.quantity ?: return@mapNotNull null
            val food = d.foodId?.let(catalog::food)
            val kind = Beans.kind(food?.name, d.name, q.unit) ?: return@mapNotNull null
            val grams = Beans.cookedGrams(q, food, kind) ?: return@mapNotNull null
            Triple(entry, kind, grams)
        }.groupBy { (e, k) -> e.id to k.type.id }.values.mapNotNull { rows ->
            val (entry, kind, _) = rows.first()
            val recipeId = recipeIdOf(entry) ?: return@mapNotNull null
            Need(
                entry, recipeId, recipeTitle(recipeId) ?: recipeId, kind.type, rows.sumOf { it.third }, canned = rows.any { it.second.form != BeanForm.DRIED },
                recipeMinutes = (recipeMinutes(recipeId) ?: DEFAULT_RECIPE_MINUTES).coerceIn(0, 6 * 60),
            )
        }.sortedWith(compareBy({ it.entry.date }, { ThawPlan.mealMinute(it.entry.occasionId) }, { it.type.id }))
    }

    /**
     * Cooked beans at home that count toward a meal: cooked or canned stock with a weight (or a count of cans),
     * and batches being cooked for the weight they're expected to make. Dried beans don't count, and neither does
     * anything nobody has counted.
     */
    fun stock(items: List<InventoryItem>, matches: Map<String, String>, catalog: FoodCatalog): List<BeanStock> =
        items.filter { it.level != StockLevel.OUT && it.level != StockLevel.LOW && !it.isLeftover }.mapNotNull { item ->
            val foodId = InventoryStock.foodIdOf(item, matches)
            val food = foodId?.let(catalog::food)
            val kind = Beans.kind(food?.name, item.name, item.quantity?.unit) ?: return@mapNotNull null
            if (item.inProgress) {
                val expected = BeanPrep.expectedCookedGrams(item) ?: return@mapNotNull null
                return@mapNotNull BeanStock(kind.type, expected, null, inProgress = true)
            }
            if (kind.form == BeanForm.DRIED) return@mapNotNull null
            val q = item.quantity ?: return@mapNotNull null
            val grams = when {
                q.unit == MeasureUnit.CAN && food?.grams(Quantity(1.0, q.unit)) == null -> q.amount * (item.unitSize?.let { Beans.cookedGrams(it, food, kind) } ?: Beans.CAN_GRAMS)
                else -> InventoryStock.gramsPerUnit(item, food)?.let { it * q.amount }
            } ?: return@mapNotNull null
            if (grams <= 0) return@mapNotNull null
            BeanStock(kind.type, grams, ShelfLife.useBy(item, food).date)
        }

    /** Puts [stock] toward [needs], earliest meal first, only stock that keeps until the meal and is the same type (a generic "beans" takes any). */
    fun cover(needs: List<Need>, stock: List<BeanStock>): List<Covered> {
        val left = stock.map { it.grams }.toDoubleArray()
        return needs.map { need ->
            var want = need.cookedGrams
            var got = 0.0
            for (i in stock.indices) {
                if (want <= 1e-6) break
                val s = stock[i]
                if (left[i] <= 1e-6) continue
                if (s.type != need.type && need.type != BeanTypes.GENERIC) continue
                if (s.useBy != null && s.useBy < need.entry.date) continue
                val take = minOf(want, left[i])
                left[i] -= take
                want -= take
                got += take
            }
            Covered(need, got)
        }
    }

    /**
     * Upcoming prep for meals from [now] (yyyy-MM-ddTHH:mm) for [daysAhead] days, soonest start first. Empty when
     * [homemade] is off. A meal whose time has passed gives nothing. [spec] is the template whose stages set the lead time.
     */
    fun compute(
        needs: List<Need>,
        stock: List<BeanStock>,
        now: IsoDateTime,
        homemade: Boolean,
        daysAhead: Int = 7,
        /** Soak first (overnight). Off unless the household soaks. */
        soak: Boolean = false,
        /** Minutes of natural release after the pressure cook. */
        releaseMinutes: Int = BeanPrep.DEFAULT_RELEASE_MINUTES,
    ): List<UpcomingPrepItem> {
        if (!homemade) return emptyList()
        val today = now.take(10)
        val last = IsoDates.plusDays(today, daysAhead.coerceIn(0, 60))
        val nowMinute = ThawPlan.parse(now)
        val coming = needs.filter { n ->
            n.entry.cookedOn == null && n.entry.date in today..last && at(n.entry) > nowMinute
        }
        val open = cover(coming, stock).filter { it.toCook > 1.0 }
        return open.groupBy { it.need.type }.values.flatMap { sameType ->
            val sorted = sameType.sortedBy { at(it.need.entry) }
            val batches = mutableListOf<MutableList<Covered>>()
            for (c in sorted) {
                val batch = batches.lastOrNull()?.takeIf { IsoDates.daysBetween(it.first().need.entry.date, c.need.entry.date) <= BATCH_DAYS }
                if (batch != null) batch += c else batches += mutableListOf(c)
            }
            batches.map { batch -> item(batch, nowMinute, soak, releaseMinutes) }
        }.sortedWith(compareBy({ it.startBy }, { it.neededBy }))
    }

    private fun item(batch: List<Covered>, nowMinute: Long, soak: Boolean, releaseMinutes: Int): UpcomingPrepItem {
        val first = batch.first().need
        val type = first.type
        val soaked = soak && type.soakHours > 0
        val leadMinutes = BeanPrep.leadMinutes(type, soaked, releaseMinutes)
        val mealMinute = at(first.entry)
        // The beans are wanted when the recipe starts, not when it is eaten.
        val neededMinute = mealMinute - first.recipeMinutes
        val startMinute = quiet(neededMinute - leadMinutes)
        val toCook = batch.sumOf { it.toCook }
        val dry = BeanPrep.dryFor(type, toCook)
        val status = when {
            startMinute < nowMinute -> PrepStatus.OVERDUE
            startMinute - nowMinute <= DUE_SOON_MINUTES -> PrepStatus.DUE_SOON
            else -> PrepStatus.UPCOMING
        }
        return UpcomingPrepItem(
            beanType = type.id, beanLabel = type.label, forRecipeId = first.recipeId, forRecipeTitle = first.recipeTitle,
            mealDate = first.entry.date, occasionId = first.entry.occasionId,
            mealAt = ThawPlan.stamp(mealMinute), neededBy = ThawPlan.stamp(neededMinute), startBy = ThawPlan.stamp(startMinute), status = status,
            neededCookedGrams = toCook, dryGrams = dry, soak = soaked, leadHours = leadMinutes / 60.0, releaseMinutes = releaseMinutes,
            alsoFor = batch.drop(1).map { PrepMeal(it.need.entry.id, it.need.recipeId, it.need.recipeTitle, it.need.entry.date, it.need.entry.occasionId, it.toCook) },
            atHomeGrams = batch.sumOf { it.fromStock },
            start = StartCall(template = BeanPrep.TEMPLATE, beanType = type.id, amount = dry, soak = soaked, releaseMinutes = releaseMinutes, name = "Cooked ${type.label}"),
        )
    }

    private fun at(entry: PlanEntry): Long = ThawPlan.parse(entry.date) + ThawPlan.mealMinute(entry.occasionId)

    /** A start time in the quiet hours moves back to 9 pm the evening before. */
    private fun quiet(minute: Long): Long {
        val day = minute.floorDiv(1440L)
        val of = (minute - day * 1440).toInt()
        return when {
            of >= QUIET_FROM -> day * 1440 + EVENING
            of < QUIET_TO -> (day - 1) * 1440 + EVENING
            else -> minute
        }
    }
}

/**
 * Shopping lists for households that prefer homemade beans: a planned recipe line asking for canned beans isn't
 * bought, because a batch cooked at home covers it. The line is still shown ([HomeCookedBeans]), with how much of it
 * is already at home and how much is to cook. Lines it can't cover (a bean we can't weigh, a type we don't know)
 * stay as they were.
 */
object HomemadeBeans {
    /** One bean line the household covers itself. */
    data class Line(val name: String, val foodId: String?, val beanType: String, val beanLabel: String, val neededCookedGrams: Double, val atHomeGrams: Double) {
        val toCookGrams: Double get() = (neededCookedGrams - atHomeGrams).coerceAtLeast(0.0)
        val dryGrams: Double? get() = BeanTypes.ALL.firstOrNull { it.id == beanType }?.let { BeanPrep.dryFor(it, toCookGrams) }?.takeIf { toCookGrams > 1.0 }

        fun text(system: UnitSystem): String =
            "Covered by home-cooked beans: ${Beans.weightText(neededCookedGrams, system)} cooked $beanLabel" +
                (if (atHomeGrams > 1.0) ", ${Beans.weightText(atHomeGrams, system)} already at home" else "") +
                (dryGrams?.let { ", cook ${Beans.weightText(it, system)} dry" } ?: "")
    }

    class Split(val demands: List<Demand>, val lines: List<Line>)

    /**
     * [demands] without the canned bean lines a home-cooked batch can cover, and those lines apart. Dried bean
     * lines stay (they're bought as dry beans). Does nothing when [homemade] is off.
     */
    fun split(demands: List<Demand>, homemade: Boolean, catalog: FoodCatalog, stock: List<UpcomingPrep.BeanStock>): Split {
        if (!homemade) return Split(demands, emptyList())
        val covered = mutableMapOf<Int, Pair<BeanKind, Double>>()
        demands.forEachIndexed { i, d ->
            if (d.explicit) return@forEachIndexed
            val q = d.quantity ?: return@forEachIndexed
            val food = d.foodId?.let(catalog::food)
            val kind = Beans.kind(food?.name, d.name, q.unit) ?: return@forEachIndexed
            if (kind.form == BeanForm.DRIED) return@forEachIndexed
            val grams = Beans.cookedGrams(q, food, kind) ?: return@forEachIndexed
            covered[i] = kind to grams
        }
        if (covered.isEmpty()) return Split(demands, emptyList())
        // Stock goes to the earliest meals first, per bean type.
        val left = stock.map { it.grams }.toDoubleArray()
        val rows = covered.entries.sortedBy { demands[it.key].date ?: "" }.map { (i, kg) ->
            val d = demands[i]
            var want = kg.second
            var got = 0.0
            for (i in stock.indices) {
                if (want <= 1e-6) break
                val s = stock[i]
                if (left[i] <= 1e-6 || (s.type != kg.first.type && kg.first.type != BeanTypes.GENERIC)) continue
                if (s.useBy != null && d.date != null && s.useBy < d.date) continue
                val take = minOf(want, left[i])
                left[i] -= take; want -= take; got += take
            }
            Triple(d, kg, got)
        }
        val lines = rows.groupBy { (d, kg) -> (d.foodId ?: d.name.lowercase()) + "|" + kg.first.type.id }.values.map { same ->
            val (d, kg) = same.first()
            Line(
                d.foodId?.let(catalog::food)?.name ?: d.name, d.foodId, kg.first.type.id, kg.first.type.label,
                same.sumOf { it.second.second }, same.sumOf { it.third },
            )
        }.sortedBy { it.name.lowercase() }
        return Split(demands.filterIndexed { i, _ -> i !in covered }, lines)
    }
}
