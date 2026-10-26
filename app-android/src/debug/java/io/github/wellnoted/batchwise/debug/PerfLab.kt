package io.github.wellnoted.batchwise.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import io.github.wellnoted.batchwise.container
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.RecipeSource
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.state.SyncChanges
import io.github.wellnoted.batchwise.core.state.SyncEvent
import io.github.wellnoted.batchwise.core.state.SyncPush
import io.github.wellnoted.batchwise.core.state.SyncPushResult
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.data.AppCatalog
import io.github.wellnoted.batchwise.data.AppJson
import io.github.wellnoted.batchwise.data.Store
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.SyncTransport
import io.github.wellnoted.batchwise.data.ThisPhone
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.random.Random

/**
 * Debug builds only: fills the phone with a large invented library and replays
 * synced batches, for measuring how screens cope. Nothing here comes from a real
 * export: titles, amounts and steps are made up, and foods are picked from the
 * bundled USDA database.
 *
 *   adb shell am broadcast -n io.github.wellnoted.batchwise/.debug.PerfLab --es op seed [--ei recipes 4000] [--ei photos 400]
 *   adb shell am broadcast -n io.github.wellnoted.batchwise/.debug.PerfLab --es op sync [--ei events 40]
 *
 * "seed" replaces everything, the way a phone that just joined a household takes
 * the server's snapshot. "sync" runs the real [SyncClient] pull against a fake
 * server holding [events] batches from another phone.
 */
class PerfLab : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.container
        val op = intent.getStringExtra("op")
        val pending = goAsync()
        Thread {
            val t0 = System.nanoTime()
            try {
                when (op) {
                    "seed" -> seed(c.store, c.catalog, c.imagesDir, intent.getIntExtra("recipes", 4000), intent.getIntExtra("photos", 400))
                    "sync" -> sync(c.store, intent.getIntExtra("events", 40))
                    else -> Log.w(TAG, "unknown op $op")
                }
                Log.i(TAG, "op $op done in ${(System.nanoTime() - t0) / 1_000_000} ms")
            } catch (e: Throwable) {
                Log.e(TAG, "op $op failed", e)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val TAG = "BWPerf"

        fun seed(store: Store, catalog: AppCatalog, imagesDir: File, recipeCount: Int, photos: Int) {
            val foods = InventedLibrary.FOOD_WORDS.mapNotNull { (word, role) ->
                catalog.candidates(listOf(word), 5).firstOrNull()?.let { InventedLibrary.FoodPick(it.id, word, role) }
            }
            Log.i(TAG, "seed: ${foods.size} foods from the USDA database")
            // Household copies of USDA foods (moved to another aisle), as a real household collects.
            val userFoods = InventedLibrary.FOOD_WORDS.flatMap { (word, _) -> catalog.candidates(listOf(word), 5) }.distinctBy { it.id }
                .map { it.copy(storeSection = "Aisle ${it.id.hashCode().mod(12) + 1}") }
            val snap = InventedLibrary.snapshot(Random(42), recipeCount, foods, Monday.now()).let { s ->
                s.copy(
                    library = s.library.copy(foods = userFoods),
                    // Confirmed matches for invented ingredient names, like a matched import's memory.
                    data = s.data.copy(ingredientMatches = (1..1500).associate { "invented ingredient $it" to foods[it % foods.size].id }),
                )
            }
            val t0 = System.nanoTime()
            store.replaceWith(snap)
            Log.i(TAG, "seed: replaceWith took ${(System.nanoTime() - t0) / 1_000_000} ms")
            store.setMeta(SyncClient.META_LAST_SEQ, "1000")
            ThisPhone.set(store, InventedLibrary.PEOPLE.first().id)
            imagesDir.mkdirs()
            snap.library.recipes.take(photos).forEachIndexed { i, r ->
                val f = File(imagesDir, "${r.id}.jpg")
                if (!f.exists()) photo(i, f)
                store.setImagePath(r.id, f.path)
            }
            Log.i(TAG, "seed: photos took ${(System.nanoTime() - t0) / 1_000_000} ms since the snapshot started")
            Log.i(TAG, "seed: ${snap.library.recipes.size} recipes, ${snap.library.foods.size} foods, ${snap.data.ingredientMatches.size} matches, ${snap.data.plan.size} plan entries, $photos photos")
        }

        /** A 1080×720 photo, the size the importer keeps. */
        private fun photo(i: Int, out: File) {
            val b = Bitmap.createBitmap(1080, 720, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(b)
            val r = Random(i)
            canvas.drawColor(Color.rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256)))
            val p = Paint()
            repeat(40) {
                p.color = Color.rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256))
                canvas.drawCircle(r.nextFloat() * 1080, r.nextFloat() * 720, 20 + r.nextFloat() * 120, p)
            }
            out.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            b.recycle()
        }

        /**
         * Replays [events] batches as another phone would have pushed them: dishes
         * re-filed (25 recipes a batch, like Categorize), plan edits and Eaten marks.
         */
        fun sync(store: Store, events: Int) {
            val after = store.meta(SyncClient.META_LAST_SEQ)?.toLongOrNull() ?: 0
            val r = Random(after)
            val monday = Monday.now()
            val ids = store.summaries().map { it.id }
            val plan = store.planEntries(monday.toString(), monday.plusDays(13).toString())
            val feed = (1..events).map { n ->
                val changes: List<Change> = when (n % 4) {
                    0 -> plan.shuffled(r).take(6).map { e -> Change.UpsertPlanEntry(e.copy(source = io.github.wellnoted.batchwise.core.household.MealSource.FromRecipe(ids.random(r)))) }
                    1 -> plan.shuffled(r).take(4).map { e -> Change.SetEaten(e.id, e.attendees.first().personId, e.date, r.nextBoolean()) }
                    else -> ids.shuffled(r).take(25).mapNotNull { id ->
                        store.recipe(id)?.let { rec -> Change.UpsertRecipe(rec.copy(tags = rec.tags + "synced:${after + n}")) }
                    }
                }
                SyncEvent(after + n, "e${after + n}", java.time.Instant.now().toString(), "Other phone", "phone-other", "Batch $n", changes)
            }
            val transport = object : SyncTransport {
                override fun get(path: String): String {
                    if (!path.startsWith("/sync/changes")) throw IOException("not on the fake server: $path")
                    val q = path.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
                    val since = q["after"]!!.toLong()
                    val page = feed.filter { it.seq > since }.take(q["limit"]!!.toInt())
                    return AppJson.encodeToString(SyncChanges.serializer(), SyncChanges(page, feed.last().seq))
                }

                // Takes whatever this phone pushes (its Eaten marks, the first time) without feeding it back.
                override fun post(path: String, body: String): String {
                    if (path != "/sync/push") throw IOException("not on the fake server: $path")
                    val push = AppJson.decodeFromString(SyncPush.serializer(), body)
                    return AppJson.encodeToString(SyncPushResult.serializer(), SyncPushResult(push.batches.indices.map { 900_000L + it }, emptyList(), feed.last().seq))
                }
            }
            val report = SyncClient(store, transport, "phone-this").sync()
            Log.i(TAG, "sync: pulled ${report.pulledEvents} events, error=${report.error}")
        }
    }
}

private object Monday {
    fun now(): LocalDate = LocalDate.now().with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
}

/** A made-up recipe library and a two-person household with two weeks planned. */
object InventedLibrary {
    data class FoodPick(val id: String, val word: String, val role: Role)

    val PEOPLE = listOf(Person("riley", "Riley", kcalOverride = 2300.0), Person("sam", "Sam", kcalOverride = 1700.0))

    val FOOD_WORDS = listOf(
        "chicken" to Role.PROTEIN, "beef" to Role.PROTEIN, "salmon" to Role.PROTEIN, "tofu" to Role.PROTEIN, "egg" to Role.PROTEIN,
        "turkey" to Role.PROTEIN, "shrimp" to Role.PROTEIN, "yogurt" to Role.PROTEIN, "lentils" to Role.PROTEIN,
        "rice" to Role.CARB, "pasta" to Role.CARB, "oats" to Role.CARB, "potato" to Role.CARB, "quinoa" to Role.CARB, "bread" to Role.CARB,
        "tortilla" to Role.CARB, "banana" to Role.CARB,
        "oil" to Role.FAT, "butter" to Role.FAT, "avocado" to Role.FAT, "almonds" to Role.FAT, "cheese" to Role.FAT,
        "broccoli" to Role.VEG, "spinach" to Role.VEG, "carrot" to Role.VEG, "onion" to Role.VEG, "tomato" to Role.VEG,
        "zucchini" to Role.VEG, "peppers" to Role.VEG, "mushrooms" to Role.VEG, "kale" to Role.VEG,
        "garlic" to Role.FLAVOR, "paprika" to Role.FLAVOR, "cumin" to Role.FLAVOR, "salt" to Role.FLAVOR, "lemon" to Role.FLAVOR,
        "ginger" to Role.FLAVOR, "soy sauce" to Role.FLAVOR, "honey" to Role.FLAVOR,
    )

    private val STYLES = listOf("Smoky", "Zesty", "Garlicky", "Herbed", "Spicy", "Sheet-Pan", "One-Pot", "Crispy", "Sticky", "Creamy", "Lemony", "Roasted", "Golden", "Harvest", "Weeknight")
    private val MAINS = listOf("Bowl", "Skillet", "Bake", "Stir-Fry", "Tacos", "Curry", "Salad", "Soup", "Wraps", "Casserole", "Chili", "Pasta")
    private val BREAKFASTS = listOf("Overnight Oats", "Pancakes", "Frittata", "Egg Muffins", "Breakfast Hash", "Granola Parfait")
    private val SNACKS = listOf("Energy Bites", "Protein Bars", "Hummus Dip", "Trail Mix", "Fat Bombs")

    fun snapshot(r: Random, count: Int, foods: List<FoodPick>, monday: LocalDate): Snapshot {
        val recipes = recipes(r, count, foods)
        val people = PEOPLE
        val attendees = people.map { Attendee(it.id) }
        val byKind = recipes.groupBy { kind(it.title) }
        val plan = mutableListOf<PlanEntry>()
        for (occasion in listOf("breakfast", "lunch", "dinner", "snack1")) {
            val pool = byKind[if (occasion == "breakfast") "b" else if (occasion == "snack1") "s" else "m"]!!
            var day = 0
            // Batch cooking: each dish covers two to three days.
            while (day < 14) {
                val rec = pool.random(r)
                repeat(minOf(2 + r.nextInt(2), 14 - day)) {
                    plan += PlanEntry.ofRecipe(monday.plusDays(day.toLong()).toString(), occasion, rec.id, attendees)
                    day++
                }
            }
        }
        val eaten = plan.filter { it.date < LocalDate.now().toString() }.flatMap { e -> people.map { EatenMark(e.id, it.id, e.date) } }
        return Snapshot(
            library = BatchWiseDocument(recipes = recipes, foods = emptyList()),
            data = HouseholdData(household = Household(people = people), plan = plan, eaten = eaten),
        )
    }

    private fun kind(title: String) = when {
        BREAKFASTS.any { it in title } -> "b"
        SNACKS.any { it in title } -> "s"
        else -> "m"
    }

    /** About three versions per dish, like an export that keeps every diet and size version, plus some forks. */
    fun recipes(r: Random, count: Int, foods: List<FoodPick>): List<Recipe> {
        val out = ArrayList<Recipe>(count)
        var dish = 0
        while (out.size < count) {
            dish++
            val kindRoll = r.nextInt(10)
            val base = when {
                kindRoll < 2 -> STYLES.random(r) + " " + foods.filter { it.role == Role.CARB }.random(r).word.cap() + " " + BREAKFASTS.random(r)
                kindRoll < 3 -> STYLES.random(r) + " " + foods.filter { it.role == Role.FAT }.random(r).word.cap() + " " + SNACKS.random(r)
                else -> STYLES.random(r) + " " + foods.filter { it.role == Role.PROTEIN }.random(r).word.cap() + " " + MAINS.random(r)
            }
            val title = "$base No. $dish"
            val first = recipe(r, "inv-$dish-1", title, foods, null)
            out += first
            val versions = 1 + r.nextInt(4)
            for (v in 2..versions) {
                if (out.size >= count) break
                out += if (r.nextInt(6) == 0) recipe(r, "inv-$dish-$v", "$title (my way)", foods, first.id)
                else recipe(r, "inv-$dish-$v", title, foods, null)
            }
        }
        return out
    }

    private fun recipe(r: Random, id: String, title: String, foods: List<FoodPick>, parentId: String?): Recipe {
        val lines = buildList {
            for (role in listOf(Role.PROTEIN, Role.CARB, Role.FAT, Role.VEG, Role.VEG, Role.FLAVOR, Role.FLAVOR, Role.FLAVOR)) {
                val f = foods.filter { it.role == role }.random(r)
                val (q, u) = when (role) {
                    Role.PROTEIN, Role.CARB -> (200 + r.nextInt(400)).toDouble() to MeasureUnit.G
                    Role.FAT -> (1 + r.nextInt(3)).toDouble() to MeasureUnit.TBSP
                    Role.VEG -> (1 + r.nextInt(3)).toDouble() to MeasureUnit.CUP
                    else -> (1 + r.nextInt(2)).toDouble() to MeasureUnit.TSP
                }
                add(RecipeIngredient(f.word, f.id, q, u, role = role, sourceText = "$q ${u.name.lowercase()} ${f.word}"))
            }
            // Some lines nobody has matched yet.
            if (r.nextInt(5) == 0) add(RecipeIngredient("pinch of invented spice", null, null, null))
        }
        return Recipe(
            id = id, title = title, servings = (2 + r.nextInt(5)).toDouble(), ingredients = lines,
            steps = (1..(4 + r.nextInt(5))).map { Step("Step $it: combine the ${lines.random(r).name} with the ${lines.random(r).name}, then cook for ${5 + r.nextInt(20)} minutes, stirring now and then until it looks done.") },
            intro = "An invented recipe for load testing. ".repeat(3),
            parentId = parentId,
            tags = if (r.nextInt(8) == 0) setOf("meal:main") else emptySet(),
            prepMinutes = 10 + r.nextInt(50),
            source = RecipeSource("invented", externalId = id),
        )
    }

    private fun String.cap() = replaceFirstChar { it.uppercase() }
}
