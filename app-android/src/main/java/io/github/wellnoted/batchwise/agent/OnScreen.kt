package io.github.wellnoted.batchwise.agent

/**
 * What the person is looking at when they speak to the assistant, so "this recipe" and
 * "I'm out of rice" mean something. It goes to the model as a short note ahead of their
 * words ([preamble]); the chat shows only what they said, with [label] beside it.
 */
sealed interface OnScreen {
    /** "Stir fry" or "Prep session", shown beside the message in the chat. */
    val label: String

    /** A recipe's page, opened from the library or from a planned meal ([date], [occasionId], [entryId]). */
    data class Recipe(
        val recipeId: String,
        val title: String,
        /** "Pepper version", when this is one of several versions of the dish. */
        val versionLabel: String? = null,
        val date: String? = null,
        val occasionId: String? = null,
        val entryId: String? = null,
    ) : OnScreen {
        override val label get() = title
    }

    /** A batch-cooking session over several recipes; [focusId] is the recipe card the mic was pressed on. */
    data class PrepSession(
        val from: String,
        val to: String,
        val recipes: List<SessionRecipe>,
        val focusId: String? = null,
    ) : OnScreen {
        val focus: SessionRecipe? get() = recipes.firstOrNull { it.recipeId == focusId }
        override val label get() = focus?.let { "Prep session · ${it.title}" } ?: "Prep session"
    }

    data class SessionRecipe(val recipeId: String, val title: String, val meals: List<SessionMeal>)

    /** A planned meal the session cooks, so the assistant can move it to another version. */
    data class SessionMeal(val entryId: String, val date: String, val occasionId: String, val people: List<String>)
}

object OnScreenNotes {
    /**
     * How to read a change asked for by voice from a recipe or a prep session. Part of the phone's
     * system prompt, and repeated in each [preamble] so an agent on the computer follows it too.
     */
    val SUBSTITUTIONS = """
        Swapping ingredients ("use peppers instead of broccoli", "substitute X for Y", "make it with quinoa"):
        - Make a version, not an edit: get_recipe, change only what differs, and save_recipe with a new id, variant_of the recipe's id and a short variant_label naming the swap (e.g. "Pepper", "Quinoa"). Change the recipe itself only when they say so ("change the recipe", "edit it", "fix the recipe").
        - Link every new ingredient to a food with search_foods and give a sensible amount for the full servings, so portions still balance. Take out what it replaces; update a step only if it names the old ingredient.
        - Say what you saved in one short sentence ("Saved 'Pepper' as a version of Stir fry").
    """.trimIndent()

    val PREP_SWAPS = """
        In a prep session, "I'm out of X" or "use Y instead" is for this cook: make the version as above, then move this session's planned meals of that recipe to it with set_meal (same date, occasion and people, recipe_id the new version), so the cook, portions and containers use it. The original recipe stays as it was.
    """.trimIndent()

    /** The note the model sees ahead of the person's words. Short: it rides on every voice turn. */
    fun preamble(on: OnScreen): String = buildString {
        appendLine("[The person spoke this from the BatchWise app, hands busy. What's on their screen:]")
        when (on) {
            is OnScreen.Recipe -> {
                append("- Recipe: ${on.title} (id ${on.recipeId})")
                on.versionLabel?.let { append(", the '$it' version") }
                appendLine(". \"This recipe\" means this one.")
                if (on.date != null) {
                    append("- Opened from ${on.occasionId ?: "a meal"} on ${on.date}")
                    on.entryId?.let { append(" (planned meal $it)") }
                    appendLine(".")
                }
                append(SUBSTITUTIONS)
            }
            is OnScreen.PrepSession -> {
                appendLine("- A prep session cooking the meals planned ${on.from} to ${on.to}:")
                on.recipes.forEach { r ->
                    append("  - ${r.title} (id ${r.recipeId})")
                    if (r.meals.isNotEmpty()) append(": " + r.meals.joinToString("; ") { m -> "${m.occasionId} ${m.date} for ${m.people.joinToString()} (entry ${m.entryId})" })
                    appendLine()
                }
                on.focus?.let { appendLine("- They pressed the mic on ${it.title}: \"this recipe\" means that one.") }
                appendLine(SUBSTITUTIONS)
                append(PREP_SWAPS)
            }
        }
        appendLine()
        append("[What they said:]")
    }

    /** What the model is sent for a turn: the note, then their words. */
    fun withPreamble(on: OnScreen?, text: String): String = if (on == null) text else preamble(on) + "\n" + text
}
