package io.github.wellnoted.batchwise.core.cooking

/** What a staple food is, which decides how it is cooked. */
enum class StapleKind { BEAN, LENTIL, RICE, GRAIN, PASTA }

/**
 * One staple's cooking times, from dry. [stovetopMinutes] is the simmer or boil once it is going; [pressureMinutes] is
 * high pressure in an Instant Pot (null when it isn't cooked that way), followed by [releaseMinutes] of natural release.
 * These are typical published figures for common varieties, not promises: the packet or the cook's own pot wins.
 */
data class Staple(
    val id: String,
    val label: String,
    val kind: StapleKind,
    /** Regex alternatives (whole words, lowercase) that name it in a step or ingredient. */
    val words: List<String>,
    val stovetopMinutes: Int,
    val pressureMinutes: Int? = null,
    val releaseMinutes: Int = 10,
    /** Water per dry cup and anything else worth saying ("rinse first"). */
    val tip: String = "",
) {
    private val pattern = Regex(words.joinToString("|") { "\\b(?:$it)" }, RegexOption.IGNORE_CASE)
    fun matches(text: String) = pattern.containsMatchIn(text)

    /** Total minutes from sealing the pot to opening it, bar coming up to pressure. */
    val pressureTotalMinutes: Int? get() = pressureMinutes?.plus(releaseMinutes)
}

/**
 * The reference table of cooking times for beans, lentils, rice, grains and pasta. Adding a food is one line in [ALL]:
 * it then drives the timer offered for "cook according to the packet" steps and the Instant Pot conversion of
 * dried-bean steps. Order matters: the first entry whose words match wins, so specific names come before general ones.
 */
object CookingReference {
    val ALL: List<Staple> = listOf(
        // Pasta and noodles first: "brown rice noodles" are noodles.
        Staple("pasta", "pasta", StapleKind.PASTA, listOf("pasta", "spaghetti", "linguine", "penne", "fusilli", "macaroni", "rigatoni", "fettuccine", "orzo", "gnocchi", "tortellini", "ravioli"), 10, tip = "Boil in plenty of salted water."),
        Staple("noodles", "noodles", StapleKind.PASTA, listOf("noodle", "ramen"), 7),

        // Beans (pressure times match the Instant Pot bean prep: unsoaked, high pressure).
        Staple("chickpea", "chickpeas", StapleKind.BEAN, listOf("chickpea", "garbanzo"), 100, 40, 15, "Soaking overnight cuts the stovetop time to about an hour."),
        Staple("black-bean", "black beans", StapleKind.BEAN, listOf("black beans?"), 90, 28, 15),
        Staple("kidney-bean", "kidney beans", StapleKind.BEAN, listOf("kidney beans?"), 90, 32, 15, "Boil hard for 10 minutes first: raw kidney beans are toxic."),
        Staple("pinto-bean", "pinto beans", StapleKind.BEAN, listOf("pinto"), 90, 35, 15),
        Staple("white-bean", "white beans", StapleKind.BEAN, listOf("cannellini", "navy beans?", "great northern", "white beans?", "haricot"), 80, 35, 15),
        Staple("lima-bean", "lima beans", StapleKind.BEAN, listOf("lima"), 60, 30, 15),
        Staple("black-eyed-pea", "black-eyed peas", StapleKind.BEAN, listOf("black[- ]eyed"), 45, 12, 10),
        Staple("bean", "dried beans", StapleKind.BEAN, listOf("beans?"), 90, 38, 15),

        // Lentils and split peas.
        Staple("red-lentil", "red lentils", StapleKind.LENTIL, listOf("red lentils?", "split red"), 20, 5, 5),
        Staple("split-pea", "split peas", StapleKind.LENTIL, listOf("split peas?"), 45, 15, 10),
        Staple("lentil", "lentils", StapleKind.LENTIL, listOf("lentils?"), 30, 12, 10, "Green, brown and black lentils hold their shape."),

        // Rice. Brown before white, wild before both, so "brown rice" never falls through to "rice".
        Staple("brown-rice", "brown rice", StapleKind.RICE, listOf("brown rice"), 40, 22, 10, "1 cup rice to 2 cups water."),
        Staple("wild-rice", "wild rice", StapleKind.RICE, listOf("wild rice"), 50, 28, 10),
        Staple("basmati", "basmati rice", StapleKind.RICE, listOf("basmati"), 15, 4, 10, "Rinse until the water runs clear."),
        Staple("jasmine", "jasmine rice", StapleKind.RICE, listOf("jasmine"), 15, 4, 10),
        Staple("rice", "white rice", StapleKind.RICE, listOf("rice"), 15, 4, 10, "1 cup rice to 1.5 cups water."),

        // Other grains.
        Staple("quinoa", "quinoa", StapleKind.GRAIN, listOf("quinoa"), 15, 1, 10, "Rinse first. 1 cup to 2 cups water."),
        Staple("couscous", "couscous", StapleKind.GRAIN, listOf("couscous"), 5, tip = "Cover with boiling water and stand."),
        Staple("barley", "pearl barley", StapleKind.GRAIN, listOf("barley"), 40, 20, 10),
        Staple("farro", "farro", StapleKind.GRAIN, listOf("farro"), 30, 12, 10),
        Staple("bulgur", "bulgur", StapleKind.GRAIN, listOf("bulgur"), 15),
        Staple("millet", "millet", StapleKind.GRAIN, listOf("millet"), 20, 10, 10),
        Staple("steel-cut-oats", "steel-cut oats", StapleKind.GRAIN, listOf("steel[- ]cut"), 25, 3, 10),
        Staple("oats", "oats", StapleKind.GRAIN, listOf("oats", "oatmeal", "porridge"), 10),
    )

    /** The staple a step or ingredient names, or null. */
    fun find(text: String): Staple? = ALL.firstOrNull { it.matches(text) }

    private val COOK = Regex("""\b(cook|boil|simmer|pressure|soak)""", RegexOption.IGNORE_CASE)
    private val FROM_DRY = Regex("""\b(dried|dry|uncooked|raw|soak)\b|according to (the )?(package|packet)|as per (the )?(package|packet)""", RegexOption.IGNORE_CASE)

    /**
     * The bean or lentil a step cooks from dry, or null: a step that names a bean or lentil, cooks it, and says it is dried
     * (or leaves the time to the packet). Canned beans ("add the chickpeas and simmer") are not cooked from dry, so are left alone.
     */
    fun dryLegumeStep(text: String): Staple? {
        val s = find(text) ?: return null
        if (s.kind != StapleKind.BEAN && s.kind != StapleKind.LENTIL) return null
        if (s.pressureMinutes == null || !COOK.containsMatchIn(text) || !FROM_DRY.containsMatchIn(text)) return null
        return s
    }
}
