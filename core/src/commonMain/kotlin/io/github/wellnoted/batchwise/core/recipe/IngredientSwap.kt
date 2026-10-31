package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.Quantity

/**
 * What to leave alone in a swap. [recipeIds] skip whole recipes. A [textPatterns] entry (case-insensitive) that
 * is found in a recipe's title skips that recipe; found in an ingredient line's name it skips just that line,
 * and in either case a step or title mention of it is never rewritten.
 */
data class SwapExclusions(val recipeIds: Set<String> = emptySet(), val textPatterns: List<String> = emptyList())

/** One ingredient line that moves to the new food. */
data class LineSwap(
    val index: Int,
    val oldName: String,
    val newName: String,
    val oldFoodId: String?,
    val newFoodId: String,
    val quantity: Double?,
    val unit: String?,
    /** The line had no food before (it was matched by its name). */
    val wasUnlinked: Boolean,
)

/** A title or step rewrite. [stepIndex] is null for the title. */
data class TextEdit(val stepIndex: Int?, val before: String, val after: String)

/** [recipe] is the recipe as it will be saved. */
data class RecipeSwap(val original: Recipe, val recipe: Recipe, val lines: List<LineSwap>, val edits: List<TextEdit>)

/** Something left as it was. [lineIndex] and [where] ("title", "step 3") narrow it down; both null means the whole recipe. */
data class SwapSkip(val recipeId: String, val recipeTitle: String, val reason: String, val lineIndex: Int? = null, val where: String? = null)

data class SwapPlan(val swaps: List<RecipeSwap>, val skipped: List<SwapSkip>) {
    val recipesChanged: Int get() = swaps.size
    val linesChanged: Int get() = swaps.sumOf { it.lines.size }
}

/**
 * Replaces one food with another across recipes: relinks the lines (also ones already linked to the old food),
 * renames them, and rewrites the old name in steps and the title. Nothing here saves anything: it returns the
 * recipes as they would be, and what it would not touch, with reasons. Steps never get amounts: only the name changes.
 */
object IngredientSwap {
    /** Words that, after the name, make it a different thing ("spaghetti sauce", "rice vinegar"). */
    private val COMPOUND_FOLLOWERS = setOf(
        "sauce", "sauces", "squash", "seasoning", "vinegar", "wine", "flour", "paper", "water", "pot", "bowl", "maker", "machine", "roller",
    )

    /** Leading words dropped to find the bare name a step would use ("whole wheat spaghetti" → "spaghetti"). */
    private val MODIFIERS = setOf(
        "whole", "wheat", "grain", "wholewheat", "whole-wheat", "wholegrain", "dry", "dried", "uncooked", "cooked", "raw", "fresh", "organic", "brown", "white",
    )

    private const val LETTER = "\\p{L}\\p{N}"

    /**
     * Plans the swap of [old] for [new] in [recipes] (already narrowed to the scope). [newName] is how the new food is
     * written in recipes (default its name). With [renameText] false only the links change. With [reportUnused] a recipe
     * that doesn't use [old] is listed as skipped, which suits an explicit list of recipe ids.
     */
    fun plan(
        recipes: List<Recipe>,
        old: Food,
        new: Food,
        exclude: SwapExclusions = SwapExclusions(),
        newName: String? = null,
        renameText: Boolean = true,
        reportUnused: Boolean = false,
    ): SwapPlan {
        require(old.id != new.id) { "the old and the new food are the same" }
        val written = (newName ?: new.name).trim()
        require(written.isNotEmpty()) { "the new name is blank" }
        val patterns = exclude.textPatterns.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

        val fullNames = LinkedHashSet<String>().apply {
            add(norm(old.name)); old.aliases.forEach { add(norm(it)) }
            recipes.forEach { r -> r.ingredients.filter { it.foodId == old.id }.forEach { add(norm(it.name)) } }
            remove("")
        }
        val variants = LinkedHashSet<String>().apply {
            add(norm(old.name)); old.aliases.forEach { add(norm(it)) }
            // Short and bare forms only from names people wrote in recipes, not from the database's own names.
            recipes.forEach { r ->
                r.ingredients.filter { it.foodId == old.id }.forEach { l ->
                    val n = norm(l.name)
                    add(n); add(head(n)); bare(head(n))?.let(::add)
                }
            }
            remove("")
        }
        val nameRegex = variantRegex(variants.sortedByDescending { it.length })

        val swaps = ArrayList<RecipeSwap>()
        val skipped = ArrayList<SwapSkip>()
        for (r in recipes) {
            fun skip(reason: String, line: Int? = null, where: String? = null) = skipped.add(SwapSkip(r.id, r.title, reason, line, where))

            val candidates = r.ingredients.withIndex().filter { (_, l) ->
                l.foodId == old.id || (l.foodId == null && norm(l.name) in fullNames)
            }
            if (candidates.isEmpty()) {
                if (reportUnused) skip("it doesn't use ${old.name}")
                continue
            }
            if (r.id in exclude.recipeIds) { skip("excluded by id"); continue }
            patterns.firstOrNull { it in r.title.lowercase() }?.let { skip("excluded: the title matches '$it'"); continue }

            val usable = ArrayList<IndexedValue<RecipeIngredient>>()
            for (c in candidates) {
                val hit = patterns.firstOrNull { it in c.value.name.lowercase() }
                if (hit != null) skip("excluded: the line '${c.value.name}' matches '$hit'", c.index) else usable.add(c)
            }
            if (usable.isEmpty()) continue
            if (usable.size > 1) {
                skip("it has ${usable.size} lines for the old food (${usable.joinToString { "'${it.value.name}'" }}); swap it by hand so each gets the right replacement")
                continue
            }
            val (index, line) = usable.single()

            r.ingredients.withIndex().firstOrNull { (i, l) -> i != index && l.foodId == new.id }?.let {
                skip("it already has ${new.name} on line ${it.index + 1} ('${it.value.name}'), so swapping would list it twice", index)
                continue
            }
            val cannot = unitProblem(line, new)
            if (cannot != null) { skip(cannot, index); continue }

            val protectedPhrases = r.ingredients.withIndex().filter { it.index != index }.map { it.value.name.lowercase() }
                .filter { n -> nameRegex.containsMatchIn(n) } + patterns + written.lowercase()
            val newLineName = if (renameText) renameLine(line.name, nameRegex, written) else line.name
            val edits = ArrayList<TextEdit>()
            var title = r.title
            var steps = r.steps
            if (renameText) {
                val t = rewrite(r.title, nameRegex, written, protectedPhrases)
                t.left.forEach { skip("left '$it' alone in the title: it is a different thing", where = "title") }
                if (t.text != r.title) { edits.add(TextEdit(null, r.title, t.text)); title = t.text }
                steps = r.steps.mapIndexed { i, s ->
                    val w = rewrite(s.text, nameRegex, written, protectedPhrases)
                    w.left.forEach { skip("left '$it' alone in step ${i + 1}: it is a different thing", where = "step ${i + 1}") }
                    if (w.text == s.text) s else { edits.add(TextEdit(i, s.text, w.text)); s.copy(text = w.text) }
                }
            }
            val newLine = line.copy(
                name = newLineName, foodId = new.id,
                sourceText = if (renameText) line.sourceText?.let { rewrite(it, nameRegex, written, protectedPhrases).text } else line.sourceText,
            )
            val updated = r.copy(
                title = title, steps = steps,
                ingredients = r.ingredients.mapIndexed { i, l -> if (i == index) newLine else l },
            )
            val swap = LineSwap(index, line.name, newLineName, line.foodId, new.id, line.quantity, line.unit?.symbol, wasUnlinked = line.foodId == null)
            swaps.add(RecipeSwap(r, updated, listOf(swap), edits))
        }
        return SwapPlan(swaps, skipped)
    }

    /** Why the line's amount can't carry over to [new], or null when it can (or has no amount). */
    private fun unitProblem(line: RecipeIngredient, new: Food): String? {
        val q = line.quantity
        val unit = line.unit
        if (q == null || unit == null) return null
        if (new.grams(Quantity(q, unit)) != null) return null
        val what = when (unit.dimension) {
            Dimension.VOLUME -> "has no density, so ${unit.symbol} can't become grams"
            Dimension.COUNT -> "has no weight for one ${unit.symbol}"
            Dimension.MASS -> "can't use ${unit.symbol}"
        }
        return "${new.name} $what; change the amount by hand ('${line.name}' is ${trim(q)} ${unit.symbol})"
    }

    private fun trim(d: Double) = if (d == kotlin.math.floor(d)) d.toLong().toString() else d.toString()

    private fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")

    /** The name before a comma or bracket: "spaghetti, cooked" → "spaghetti". */
    private fun head(n: String) = n.substringBefore(',').substringBefore('(').trim()

    /** [n] without leading modifier words, when something is left and it differs. */
    private fun bare(n: String): String? {
        val words = n.split(' ', '-').filter { it.isNotEmpty() }.toMutableList()
        while (words.size > 1 && words.first() in MODIFIERS) words.removeAt(0)
        val b = words.joinToString(" ")
        return b.takeIf { it != n && it.length >= 4 }
    }

    private fun variantRegex(variants: List<String>): Regex {
        val alts = variants.joinToString("|") { v ->
            v.split(Regex("[\\s\\-]+")).filter { it.isNotEmpty() }.joinToString("[\\s\\-]+") { Regex.escape(it) }
        }
        return Regex("(?<![$LETTER])(?:$alts)(es|s)?(?![$LETTER])", RegexOption.IGNORE_CASE)
    }

    private class Rewritten(val text: String, val left: List<String>)

    /** Replaces name matches in [text], keeping case, except those inside a protected phrase or before a word that makes a different thing. */
    private fun rewrite(text: String, regex: Regex, written: String, protectedPhrases: List<String>): Rewritten {
        val ranges = protectedPhrases.flatMap { p ->
            Regex("(?<![$LETTER])${Regex.escape(p)}(?![$LETTER])", RegexOption.IGNORE_CASE).findAll(text).map { it.range }.toList()
        }
        val left = ArrayList<String>()
        val out = StringBuilder()
        var last = 0
        for (m in regex.findAll(text)) {
            if (ranges.any { it.first <= m.range.last && m.range.first <= it.last }) continue
            val next = text.substring(m.range.last + 1).trimStart().takeWhile { it.isLetter() }.lowercase()
            if (next in COMPOUND_FOLLOWERS && text.substring(m.range.last + 1).startsWith(" ")) {
                left.add(m.value + " " + next); continue
            }
            out.append(text, last, m.range.first)
            val suffix = m.groupValues[1]
            val base = matchCase(m.value.removeSuffix(suffix).ifEmpty { m.value }, written)
            out.append(if (suffix.isNotEmpty() && !written.endsWith("s", ignoreCase = true)) base + suffix.lowercase() else base)
            last = m.range.last + 1
        }
        out.append(text, last, text.length)
        return Rewritten(out.toString(), left)
    }

    /** A line's name with the old name replaced; a name that doesn't hold it (a linked "noodles") becomes the new name outright. */
    private fun renameLine(name: String, regex: Regex, written: String): String {
        val r = rewrite(name, regex, written, listOf(written.lowercase()))
        return if (r.text != name || regex.containsMatchIn(name)) r.text else matchCase(name, written)
    }

    /** Title Case words stay that way, a capital first letter is kept, otherwise the new name is used as written. */
    private fun matchCase(matched: String, written: String): String {
        val words = matched.split(' ', '-').filter { it.any(Char::isLetter) }
        return when {
            words.isNotEmpty() && words.all { it.first(Char::isLetter).isUpperCase() } && words.size > 1 ->
                written.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            matched.firstOrNull()?.isUpperCase() == true -> written.replaceFirstChar { it.uppercase() }
            else -> written
        }
    }
}
