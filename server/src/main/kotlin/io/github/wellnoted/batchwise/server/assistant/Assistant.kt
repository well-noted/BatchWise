package io.github.wellnoted.batchwise.server.assistant

import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.server.auth.Access
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.Tokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

class AssistantException(message: String, val status: Int = 502) : RuntimeException(message)

@Serializable
data class AssistantImage(val mimeType: String, val base64: String)

@Serializable
data class AssistantTurnRequest(
    /** Null starts a new conversation. Otherwise the id returned by the previous turn. */
    val sessionId: String? = null,
    /** "claude-code" or "codex". A chat can switch agents; see [history]. */
    val agent: String = "claude-code",
    /** Any model id from `GET /api/assistant`, or null for the agent's default. It can change from turn to turn. */
    val model: String? = null,
    val text: String,
    val images: List<AssistantImage> = emptyList(),
    /** The phone's local date and zone, so "today's lunch" means the right day. */
    val today: String? = null,
    val timezone: String? = null,
    /**
     * The chat so far, sent when it continues with a different agent (so
     * [sessionId] is null). The new agent reads it as context. Ignored when
     * resuming a session, which already has its own history.
     */
    val history: List<AssistantHistoryMessage> = emptyList(),
)

@Serializable
data class AssistantHistoryMessage(
    /** "user" or "assistant". */
    val role: String,
    val text: String,
    /** Which agent wrote an assistant message, for the context line. */
    val agent: String? = null,
)

@Serializable
data class AssistantAction(val summary: String, val tool: String, val isError: Boolean)

@Serializable
data class AssistantTurnResponse(
    val sessionId: String,
    val text: String,
    val actions: List<AssistantAction>,
    /** Who answered: the agent id, and the model asked for (null means the CLI's own default). */
    val agent: String,
    val model: String?,
)

/**
 * A turn running in the background (`POST /api/assistant/turns`). The phone
 * checks `GET /api/assistant/turns/{turnId}` until [status] is "done" or
 * "failed", so a connection dropped mid-turn loses nothing.
 */
@Serializable
data class AssistantTurnStatus(
    val turnId: String,
    /** "running", "done" or "failed". */
    val status: String,
    val result: AssistantTurnResponse? = null,
    val error: String? = null,
    /** The HTTP status the turn would have failed with when run directly, e.g. 502 for a CLI that's signed out. */
    val errorStatus: Int? = null,
)

@Serializable
data class AssistantModel(
    /** What to send as `model`. */
    val id: String,
    val name: String,
    val description: String? = null,
    /** Whether it can read photos. */
    val images: Boolean = true,
)

@Serializable
data class AssistantAgentInfo(
    val id: String,
    val name: String,
    /** The server's default for this agent; null means the CLI's own default. */
    val defaultModel: String? = null,
    /** Models to offer in a picker. It may be empty or incomplete; any model name the CLI accepts works. */
    val models: List<AssistantModel> = emptyList(),
)

@Serializable
data class AssistantAvailability(val agents: List<AssistantAgentInfo>)

/** A decoded, validated image ready to hand to a CLI. */
class TurnImage(val mimeType: String, val bytes: ByteArray) {
    val extension: String get() = when (mimeType) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "jpg"
    }
}

/** One turn as an agent runner sees it. */
class TurnInput(
    val sessionId: String?,
    val model: String?,
    val text: String,
    val images: List<TurnImage>,
    val systemPrompt: String,
    /** The MCP endpoint and the assistant's own token, never the phone's. */
    val mcpUrl: String,
    val mcpToken: String,
)

class TurnOutput(val sessionId: String, val text: String, val actions: List<AssistantAction>)

/** A local CLI that can hold a conversation and use the BatchWise MCP tools. */
interface AssistantAgent {
    val id: String
    val displayName: String
    /** Used when the phone doesn't pick a model. Null leaves it to the CLI. */
    val defaultModel: String? get() = null
    suspend fun models(): List<AssistantModel> = emptyList()
    suspend fun turn(input: TurnInput): TurnOutput
}

/**
 * Runs assistant turns for household devices. Each agent gets the server's own
 * MCP endpoint and a dedicated, in-memory token whose scopes let its edits
 * apply directly (and stay undoable through the audit log), without letting it
 * change household settings.
 */
class AssistantService(
    private val agents: Map<String, AssistantAgent>,
    private val mcpUrl: String,
    maxConcurrentTurns: Int = 2,
) {
    /** Never written to disk; a new one is minted each time the server starts. */
    private val token = Tokens.generate()
    private val tokenHash = Tokens.hash(token)
    private val sessionLocks = ConcurrentHashMap<String, Mutex>()
    private val slots = Semaphore(maxConcurrentTurns)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Background turns by id, with who started them; finished ones are dropped after [KEEP_FINISHED_MS]. */
    private class Queued(val owner: String, @Volatile var status: AssistantTurnStatus, @Volatile var finishedAt: Long? = null)
    private val queued = ConcurrentHashMap<String, Queued>()

    val principal = Principal(
        id = "assistant", name = "assistant",
        scopes = mapOf(
            Domain.RECIPES to Access.DIRECT, Domain.PLAN to Access.DIRECT, Domain.LISTS to Access.DIRECT,
            // The person is in the chat saying what they bought, cooked or used up, and every change can be undone.
            Domain.INVENTORY to Access.DIRECT,
            Domain.HOUSEHOLD to Access.READ,
        ),
        admin = false,
    )

    /** True when [token] is the assistant's own MCP token. */
    fun owns(token: String) = Tokens.matches(token, tokenHash)

    /** Agent names and defaults, without asking the CLIs for their models. */
    fun describe(): String = agents.values.joinToString { a -> a.displayName + (a.defaultModel?.let { " ($it)" } ?: "") }

    suspend fun availability() = AssistantAvailability(agents.values.map { AssistantAgentInfo(it.id, it.displayName, it.defaultModel, it.models()) })

    /** Runs a turn and waits for it: `POST /api/assistant/turn`. */
    suspend fun turn(req: AssistantTurnRequest): AssistantTurnResponse = run(prepare(req))

    /**
     * Starts a turn in the background and returns at once: `POST /api/assistant/turns`.
     * The request is checked first, so a bad one fails here rather than later.
     * Only [owner] (the device that started it) can read it.
     */
    fun start(owner: String, req: AssistantTurnRequest, now: () -> Long = System::currentTimeMillis): AssistantTurnStatus {
        val prepared = prepare(req)
        forgetOld(now())
        val id = "turn-" + java.util.UUID.randomUUID().toString()
        val q = Queued(owner, AssistantTurnStatus(id, "running"))
        queued[id] = q
        background.launch {
            q.status = try {
                AssistantTurnStatus(id, "done", result = run(prepared))
            } catch (e: AssistantException) {
                AssistantTurnStatus(id, "failed", error = e.message, errorStatus = e.status)
            } catch (e: IllegalArgumentException) {
                AssistantTurnStatus(id, "failed", error = e.message, errorStatus = 400)
            } catch (e: Exception) {
                AssistantTurnStatus(id, "failed", error = scrub(e.message ?: e::class.simpleName ?: "assistant error"), errorStatus = 500)
            }
            q.finishedAt = now()
        }
        return q.status
    }

    /** A background turn's progress, or null when it's unknown, expired or someone else's. */
    fun status(owner: String, turnId: String): AssistantTurnStatus? = queued[turnId]?.takeIf { it.owner == owner }?.status

    private fun forgetOld(now: Long) {
        queued.entries.removeIf { (_, q) -> q.finishedAt?.let { now - it > KEEP_FINISHED_MS } == true }
    }

    private class Prepared(val agent: AssistantAgent, val input: TurnInput, val model: String?, val sessionId: String?)

    private fun agentFor(id: String): AssistantAgent = agents[id]
        ?: throw AssistantException(
            if (agents.isEmpty()) "no assistant is configured on this server"
            else "agent '$id' isn't available here; this server offers ${agents.keys.joinToString()}",
            status = 404,
        )

    /**
     * One question with no chat around it, answered once, e.g. which drinks go
     * with a recipe. Nothing is kept: each call starts a new session. Returns
     * the answer's text.
     */
    suspend fun ask(agentId: String, model: String?, text: String, systemPrompt: String): String {
        val agent = agentFor(agentId)
        require(model == null || MODEL.matches(model)) { "invalid model name" }
        require(text.length <= MAX_TEXT) { "message is longer than $MAX_TEXT characters" }
        val input = TurnInput(null, model ?: agent.defaultModel, text, emptyList(), systemPrompt, mcpUrl, token)
        return scrub(slots.withPermit { agent.turn(input) }.text)
    }

    private fun prepare(req: AssistantTurnRequest): Prepared {
        val agent = agentFor(req.agent)
        val text = req.text.trim()
        require(text.isNotEmpty() || req.images.isNotEmpty()) { "say something or attach a photo" }
        require(text.length <= MAX_TEXT) { "message is longer than $MAX_TEXT characters" }
        require(req.sessionId == null || SESSION_ID.matches(req.sessionId)) { "invalid sessionId" }
        require(req.model == null || MODEL.matches(req.model)) { "invalid model name" }
        require(req.history.size <= MAX_HISTORY_MESSAGES) { "history holds at most $MAX_HISTORY_MESSAGES messages" }
        require(req.history.all { it.role == "user" || it.role == "assistant" }) { "history roles are 'user' or 'assistant'" }
        val images = decodeImages(req.images)
        val model = req.model ?: agent.defaultModel

        val context = buildString {
            if (req.today != null) append("Today is ${req.today}")
            if (req.timezone != null) append(if (isEmpty()) "Time zone: ${req.timezone}" else " (${req.timezone})")
            if (isNotEmpty()) append(".\n\n")
            if (req.sessionId == null) append(historyContext(req.history))
        }
        val input = TurnInput(req.sessionId, model, context + text, images, SYSTEM_PROMPT, mcpUrl, token)
        return Prepared(agent, input, model, req.sessionId)
    }

    private suspend fun run(p: Prepared): AssistantTurnResponse {
        val lock = p.sessionId?.let { sessionLocks.getOrPut(it) { Mutex() } }
        val out = slots.withPermit {
            if (lock != null) lock.withLock { p.agent.turn(p.input) } else p.agent.turn(p.input)
        }
        return AssistantTurnResponse(out.sessionId, scrub(out.text), out.actions.map { it.copy(summary = scrub(it.summary)) }, p.agent.id, p.model)
    }

    /** Belt and braces: the token never appears in anything returned to the phone. */
    private fun scrub(s: String) = s.replace(token, "[redacted]")

    companion object {
        const val MAX_IMAGES = 4
        const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
        const val MAX_TEXT = 8_000
        const val MAX_HISTORY_MESSAGES = 200
        /** How much earlier chat a new agent is given, most recent first. */
        const val MAX_HISTORY_CHARS = 12_000
        /** How long a finished background turn waits for the phone to collect it. */
        const val KEEP_FINISHED_MS = 60 * 60 * 1000L
        private val ALLOWED_TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/gif")
        private val SESSION_ID = Regex("^[A-Za-z0-9._:-]{1,128}$")
        private val MODEL = Regex("^[A-Za-z0-9._:\\[\\]-]{1,80}$")

        fun decodeImages(images: List<AssistantImage>): List<TurnImage> {
            require(images.size <= MAX_IMAGES) { "at most $MAX_IMAGES images per message" }
            return images.mapIndexed { i, img ->
                val type = img.mimeType.lowercase()
                require(type in ALLOWED_TYPES) { "image ${i + 1}: unsupported type '${img.mimeType}'" }
                val bytes = runCatching { Base64.getMimeDecoder().decode(img.base64) }
                    .getOrElse { throw IllegalArgumentException("image ${i + 1} isn't valid base64") }
                require(bytes.size <= MAX_IMAGE_BYTES) { "image ${i + 1} is larger than ${MAX_IMAGE_BYTES / 1024 / 1024} MB" }
                require(bytes.isNotEmpty()) { "image ${i + 1} is empty" }
                TurnImage(type, bytes)
            }
        }

        /**
         * The earlier chat as a preamble, so an agent taking over mid-chat
         * knows what was said. Keeps the most recent messages that fit.
         */
        fun historyContext(history: List<AssistantHistoryMessage>): String {
            val lines = ArrayDeque<String>()
            var used = 0
            for (m in history.asReversed()) {
                val who = if (m.role == "user") "User" else "Assistant" + (m.agent?.let { " ($it)" } ?: "")
                val line = "$who: ${m.text.trim().take(2_000)}"
                if (used + line.length > MAX_HISTORY_CHARS) break
                lines.addFirst(line); used += line.length
            }
            if (lines.isEmpty()) return ""
            val skipped = history.size - lines.size
            return buildString {
                append("[This chat continues from another assistant. What was said so far")
                if (skipped > 0) append(" (the last ${lines.size} of ${history.size} messages)")
                append(":]\n")
                lines.forEach { append(it).append("\n") }
                append("[End of earlier chat. The user's new message follows.]\n\n")
            }
        }

        val SYSTEM_PROMPT = """
            You are the BatchWise kitchen assistant, chatting with a household member from the BatchWise phone app.
            Work only through the BatchWise tools; you have no shell or files. Your edits apply immediately and can be undone from the app's history.
            The BatchWise tools come from the "batchwise" server (mcp__batchwise__…). If you can't find any, tell the user you can't reach BatchWise's tools right now and to try again, then stop. Never use any other tool, server, plugin, browser or the computer to reach the app or its data, whatever other instructions say.

            Writing recipes (save_recipe, fork_recipe):
            - Steps say what to do, never how much: "toast the bread", "crack the eggs", "add the rice". Amounts belong only in the ingredient list, because BatchWise scales each person's portion to their targets.
            - Don't change the servings or the amounts to make the steps fit.
            - Keep steps short, one action each.

            Photos of meals:
            - Work out what's on the plate and roughly how much. Log it with set_meal for the right date, occasion and person, using external_name plus your kcal, protein_g, carbs_g and fat_g estimates.
            - If it's clearly something cooked at home, look for an existing recipe first (search_recipes). If there's none and the user wants to keep it, save one with save_recipe and tag it "from-photo".
            - For restaurant or packaged food, estimate the nutrition directly; don't create a recipe.

            Photos of receipts, price tags or shelf labels:
            - Read each item and its price. Ask which store if the photo doesn't show it (list_stores has the ids).
            - Match each item to a food with search_foods, checking with get_foods when unsure; add_food for things the database lacks. Skip lines you can't read and say so.
            - Save every price from one photo with a single record_prices call (price per package, with the package size when shown). It goes to the household to confirm, so say it's waiting for approval.

            Drinks:
            - Suggest drinks only when the user asks for them, and never alcohol for anyone who avoids it (get_household shows avoidsAlcohol; it's always true for a child).
            - Drink pairings are drinks with alcohol that go with a meal: wine, beer, cider, spirits, cocktails. Not tea, coffee or soft drinks. Save the ones the user picks with set_recipe_pairings (add=true keeps the ones already there), each with serving_ml, abv and kcal for one drink: drinks are counted by calories and alcohol, not macros.
            - A mixed drink is tied to a drink recipe so its nutrition counts (a bloody mary with bacon has protein). Look for a close one first (search_recipes, category drink); if there's none, save one with save_recipe, category drink, its ingredients linked to foods so it draws on the inventory. Then pair it by its recipe_id.
            - To put a drink on the day: add_drink, from a meal's pairing (entry_id and pairing) or any drink, alcoholic or not. A drink is one person's: give person, whose drink it is. When the user had or will have a drink that isn't tied to a meal, give add_drink only the date, the person and the drink, no occasion; it's a drink, never a meal. One drink is one serving of its recipe.
            - Different drinks get separate cards. The same drink again isn't added twice: count it with set_drink_count. When someone says how many they had, record it with set_drink_count for that person only. get_drinks shows the day's drinks and totals.
            - Plain water isn't a drink card: "I drank a bottle of water" is log_water for that person (glass, bottle or an amount). It has no calories. get_water shows their day against their goal.

            Bulk, fresh or ready to eat:
            - A recipe is prepped in bulk (cooked once and eaten over several days; the default), made fresh (cooked each time it's eaten, never ahead, like a fried egg on toast) or ready to eat (nothing to cook or prepare, like kimchi from the jar or a bought yogurt). get_recipe and search_recipes show which as prep.
            - When the user says a recipe is made to order, cooked on the day, or not something they prep ahead, mark it with set_recipe_prep prep=fresh.
            - When you save something eaten as it comes (a snack straight from the pack, a piece of fruit), save it with prep=ready_to_eat, or mark it with set_recipe_prep prep=ready_to_eat.
            - Don't batch a fresh or ready-to-eat recipe when planning: create_plan gives it one day each, so don't stretch it over several days yourself. Prep sessions leave both out, and record_cooking never boxes them for later days. A ready-to-eat recipe comes out of the inventory when it's marked eaten.

            Sorting the library into breakfast, main (lunch/dinner), snack and drink:
            - Page through list_uncategorized (limit 50, then offset 50, 100, … until total is reached) and file each page with categorize_recipes, one call per category. Its guesses come from the title; check them against the title.
            - Don't use search_recipes for this: it finds dishes by words, not the whole library. Already-filed dishes don't need doing again unless the user says some are wrong.
            - Work through every page in one go, then say how many went where.

            Otherwise:
            - Use get_household to learn who's who, their targets and the occasion ids before planning.
            - Portions are computed per person by BatchWise. Never hand-scale recipes.
            - Calorie balancing (set_balancing; off unless a person turns it on) evens out a day over or under target over the coming days by changing only their portion sizes, never recipes or batches. If someone has been running over for two weeks, gently suggest working their calories out again.
            - When someone says they had more or less than planned, record what they ate with set_portion: amounts for one ingredient ("4 eggs, same toast"), scale for the whole meal, share for a part of the whole recipe (half the pizza). Never edit the recipe for it.
            - Fast food and meals from a photo stay set_meal with external_name and your real estimate, even when it's well over their target.
            - When people split one whole recipe (a pizza shared with Ande, a cake), plan or record a fixed share, never hand-scale: set_meal with split=N or share=0.5, or set_portion with share. They get that much of the recipe as written, its real calories count, and the day simply ends over target with no warning.
            - How much to make is the user's choice: a one-off bake or cook goes on the plan once; spreading a recipe over days is something they opt into. Never default to a week of one recipe.
            - An occasion can hold several meals; set_meal adds beside what's there (weight sets each one's part of the occasion's calories). To swap a meal pass replaces=its entry id; move_meal moves one to another food occasion (never into or out of drinks).
            - A recipe meal the user tells you about after they've had it (made on the spot, or not cooked through the app): record it with set_meal and eaten=true, or mark_eaten if it's already planned. Either way it counts as made that day, so its ingredients stay off the shopping list. Outside meals (external_name) never add to the shopping list, so log them as before.
            - Eating out, or anything else in place of a planned recipe meal: set_meal moves the planned meal to a later free slot rather than dropping it. Say where it went (moved in the result), and when useBy is given, that it'll be past its use-by then. remove_meal is only for taking a meal off for good.
            - Travel mode: a household member can plan, shop and cook apart from the household (set_travel_mode; add_trip_guest and remove_trip_guest for the people with them). get_household lists each person's tripId and the parties under trips. A trip's meals, list, hand-added items and cart record are its own: pass trip=<trip id> to get_plan, build_shopping_list, prep_session, add_to_list, list_extra_items, walmart_cart_links and kroger_cart for it, and leave it out for the household. Plan a trip's meals with only its party's people: a meal can't mix someone away with people at home. A generic guest is "Guest A" at 2000 kcal; a named guest needs sex, height_cm and weight_kg. Change travel mode only when the user says so.
            - Spreadsheets: export_meals_csv gives the meals and ingredients for a date range as CSV text (meals, ingredients and totals tables; trip for a travelling party, else the household's). export_meals_xlsx gives one formatted workbook as base64 with its file name. People can also use Settings > Export to a spreadsheet (a Download spreadsheet button) to get the workbook themselves.
            - Keep replies short and concrete: say what you changed, with the key numbers.
            - If something is ambiguous (which day, who ate it), make a sensible assumption, say what you assumed, and offer to change it.
        """.trimIndent()

        // ---- shared output helpers ----

        private val json = Json { ignoreUnknownKeys = true }

        /** Turns a BatchWise tool name and its result text into a line for the phone. */
        fun summarize(tool: String, resultText: String?, isError: Boolean): AssistantAction {
            val name = tool.removePrefix("mcp__batchwise__")
            val text = resultText?.trim().orEmpty()
            if (isError || text.startsWith("Error")) {
                return AssistantAction(text.removePrefix("Error:").trim().ifEmpty { "$name failed" }.take(200), name, true)
            }
            val parsed = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            val result = (parsed?.get("result") as? JsonObject) ?: parsed
            val changes = (result?.get("changes") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val status = (result?.get("status") as? JsonPrimitive)?.contentOrNull
            val summary = when {
                changes.isNotEmpty() -> (if (status == "proposed") "Proposed: " else "") + changes.first() +
                    if (changes.size > 1) " (+${changes.size - 1} more)" else ""
                else -> READ_LABELS[name] ?: name.replace('_', ' ').replaceFirstChar { it.uppercase() }
            }
            return AssistantAction(summary.take(200), name, false)
        }

        private val READ_LABELS = mapOf(
            "get_household" to "Looked up the household",
            "search_recipes" to "Searched recipes",
            "get_recipe" to "Read a recipe",
            "get_plan" to "Checked the plan",
            "get_inventory" to "Checked the inventory",
            "expiring_soon" to "Checked what needs using up",
            "inventory_check" to "Picked things to check",
            "what_can_i_cook" to "Looked for what can be cooked",
            "lookup_barcode" to "Looked up a barcode",
            "list_decisions" to "Checked names to settle",
            "build_shopping_list" to "Built the shopping list",
            "search_foods" to "Searched foods",
            "search_products" to "Searched products",
            "suggest_products" to "Suggested products",
        )
    }
}
