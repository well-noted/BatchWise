package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.inventory.BeanPrep
import io.github.wellnoted.batchwise.core.inventory.BeanTypes
import io.github.wellnoted.batchwise.core.inventory.Cooking
import io.github.wellnoted.batchwise.core.inventory.ProcessLogKind
import io.github.wellnoted.batchwise.core.inventory.ProcessSpec
import io.github.wellnoted.batchwise.core.inventory.ProcessStage
import io.github.wellnoted.batchwise.core.inventory.ProcessStatus
import io.github.wellnoted.batchwise.core.inventory.ProcessTemplates
import io.github.wellnoted.batchwise.core.inventory.Processes
import io.github.wellnoted.batchwise.core.inventory.UsedLine
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.web.parseLocation
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Things the household is making (ferments, cures, starters), as the server
// offers them. The model and its changes live in core (core/inventory/Processes.kt).

/** The body of start_process and `POST /api/processes`. Give [template], [recipeId], or [kind] with [stages]. */
@Serializable
data class StartProcessBody(
    /** A built-in template: kombucha, sauerkraut, sourdough-starter, cook-dried-beans. */
    val template: String? = null,
    /** cook-dried-beans: chickpea, black, kidney, pinto, white or lima. */
    @SerialName("bean_type") val beanType: String? = null,
    /** cook-dried-beans: soak overnight first. Off by default: beans go straight from dry into the pot. */
    val soak: Boolean? = null,
    /** cook-dried-beans: minutes of natural pressure release after the cook (default 20). */
    @SerialName("release_minutes") val releaseMinutes: Int? = null,
    /** A recipe that starts a process (its `process`), or any recipe with [template] or [kind] and [stages]. */
    @SerialName("recipe_id") val recipeId: String? = null,
    val kind: String? = null,
    val stages: List<ProcessStage> = emptyList(),
    /** The item's name (default the recipe's title, or the kind). */
    val name: String? = null,
    /** How much, e.g. 1 (jar) or 2 with unit L. */
    val amount: Double? = null,
    val unit: String? = null,
    val vessel: String? = null,
    val notes: String? = null,
    /** yyyy-MM-dd it was started (default today). */
    val started: String? = null,
    /** Where it sits (default the first stage's place, else the counter: other). */
    val location: String? = null,
    /** Days the finished batch keeps, for its use-by. */
    @SerialName("keep_days") val keepDays: Int? = null,
    /** From a recipe: take its ingredients out of the inventory, like cooking (default true). */
    @SerialName("use_ingredients") val useIngredients: Boolean = true,
    /** From a recipe: servings made (default the recipe's). */
    val servings: Double? = null,
)

@Serializable
data class StartProcessResult(
    val item: InventoryItem,
    val status: ProcessStatus,
    /** What came out of the inventory when started from a recipe. */
    val used: List<UsedLine> = emptyList(),
    val notTracked: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    val result: SubmitResult,
)

/** The body of log_process and `POST /api/processes/{id}/log`. */
@Serializable
data class LogProcessBody(
    /** check, feed or note. */
    val type: String = "check",
    val notes: String? = null,
    val ph: Double? = null,
    val taste: String? = null,
    /** Check (or feed) it again in this many days, instead of the stage's cadence. */
    @SerialName("next_in_days") val nextInDays: Int? = null,
    /** yyyy-MM-dd (default today). */
    val date: String? = null,
)

/** The body of advance_process and `POST /api/processes/{id}/advance`. */
@Serializable
data class AdvanceProcessBody(
    /** The stage's name (default the next one). */
    val stage: String? = null,
    /** What it is now, e.g. 6 (bottles). */
    val amount: Double? = null,
    val unit: String? = null,
    val date: String? = null,
)

/** The body of finish_process and `POST /api/processes/{id}/finish`. */
@Serializable
data class FinishProcessBody(
    /** Where it goes (default the process's finish place, e.g. the fridge). */
    val location: String? = null,
    val amount: Double? = null,
    val unit: String? = null,
    /** A new name for the finished batch. */
    val name: String? = null,
    @SerialName("food_id") val foodId: String? = null,
    /** A use-by someone gave; otherwise it's estimated from the process's keeping days. */
    val expires: String? = null,
    val date: String? = null,
)

@Serializable
data class DiscardProcessBody(val reason: String? = null, val date: String? = null)

/** The item [id] with a process, or a clear error. */
fun BatchWiseService.processItem(id: String, s: Snapshot = snapshot, active: Boolean = true): InventoryItem {
    val item = inventoryItem(id, s)
    val p = item.process ?: throw IllegalArgumentException("${item.name} isn't something being made; list_processes lists those")
    require(!active || p.active) { "${item.name} was finished on ${p.finished}" }
    return item
}

private fun quantityOf(amount: Double?, unit: String?, old: Quantity? = null): Quantity? {
    if (amount == null) return null
    require(amount > 0) { "amount must be positive" }
    val u = unit?.let { MeasureUnit.parse(it) ?: throw IllegalArgumentException("unknown unit '$it'") } ?: old?.unit ?: MeasureUnit.ITEM
    return Quantity(amount, u)
}

fun BatchWiseService.processTemplates(): List<ProcessSpec> = ProcessTemplates.ALL

/** Batches being made, the ones needing something soonest first (see core [Processes.list]). */
fun BatchWiseService.listProcesses(p: Principal, includeFinished: Boolean = false): List<ProcessStatus> {
    requireRead(p, Domain.INVENTORY)
    return Processes.list(snapshot.data.inventory, today(), includeFinished)
}

/** What needs doing today, or within [withinDays]: tasting, feeding, bottling, or anything past its longest time. */
fun BatchWiseService.processAttention(p: Principal, withinDays: Int = 0): List<ProcessStatus> {
    requireRead(p, Domain.INVENTORY)
    return Processes.attention(snapshot.data.inventory, today(), withinDays.coerceIn(0, 60))
}

/**
 * Starts a batch as one change: from a template, a recipe that makes one,
 * or a kind with its stages. Started from a recipe, its ingredients come out
 * of the inventory too, like cooking it, so one undo puts everything back.
 */
suspend fun BatchWiseService.startProcess(p: Principal, body: StartProcessBody): StartProcessResult {
    val s = snapshot
    val on = body.started?.let(::requireIsoDate) ?: today()
    val recipe = body.recipeId?.let { requireRead(p, Domain.RECIPES); recipe(it) }
    val given = body.template != null || body.kind != null || body.stages.isNotEmpty()
    val beans = body.template == BeanPrep.TEMPLATE || body.beanType != null
    val beanType = if (!beans) null else body.beanType?.let { BeanTypes.of(it) ?: throw IllegalArgumentException("bean_type is chickpea, black, kidney, pinto, white or lima") } ?: BeanTypes.GENERIC
    val soak = body.soak == true
    val release = body.releaseMinutes ?: BeanPrep.DEFAULT_RELEASE_MINUTES
    val dryGrams = if (beans) body.amount?.let { amount ->
        val unit = body.unit?.let { MeasureUnit.parse(it) ?: throw IllegalArgumentException("unknown unit '$it'") } ?: MeasureUnit.G
        require(unit.dimension == Dimension.MASS) { "for beans, amount is the dry weight: unit G, KG, OZ or LB" }
        require(amount > 0) { "amount must be positive" }
        amount * unit.toBase
    } else null
    val spec = when {
        beans -> BeanPrep.spec(beanType!!, soak, release)
        given -> ProcessSpec(body.kind, body.stages, body.template)
        recipe?.process != null -> recipe.process!!
        recipe != null -> throw IllegalArgumentException("${recipe.title} doesn't start a process: give template, or kind and stages")
        else -> throw IllegalArgumentException("give template, recipe_id, or kind and stages; process_templates lists the templates")
    }.let { it.copy(keepDays = body.keepDays ?: it.keepDays) }
    // Cooked beans are counted only when the batch is finished and someone says how much: until then the dry weight lives in the note.
    val notes = if (beanType == null) body.notes else listOfNotNull(BeanPrep.note(beanType, dryGrams, soak), body.notes?.trim()?.ifEmpty { null }).joinToString(". ")
    val item = Processes.start(
        spec, newInventoryId(), body.name ?: recipe?.title ?: beanType?.let { "Cooked ${it.label}" } ?: "", on, if (beans) null else quantityOf(body.amount, body.unit),
        body.vessel, notes, recipe?.id, body.location?.let(::parseLocation),
    )
    val cooked = if (recipe != null && body.useIngredients) {
        Cooking.cookRecipe(recipe, body.servings ?: recipe.servings, on, s, catalog(s))
    } else null
    val start = Change.StartProcess(item)
    val result = submit(p, start.describe(), cooked?.changes.orEmpty() + start)
    return StartProcessResult(item, Processes.status(item, today())!!, cooked?.used.orEmpty(), cooked?.notTracked.orEmpty(), cooked?.notes.orEmpty(), result)
}

suspend fun BatchWiseService.logProcess(p: Principal, id: String, body: LogProcessBody): SubmitResult {
    val item = processItem(id, active = false)
    val type = runCatching { ProcessLogKind.valueOf(body.type.trim().uppercase()) }.getOrNull()
        ?.takeIf { it != ProcessLogKind.STAGE } ?: throw IllegalArgumentException("type is check, feed or note")
    val on = body.date?.let(::requireIsoDate) ?: today()
    val next = body.nextInDays?.let { require(it in 0..365) { "next_in_days is 0 to 365" }; IsoDates.plusDays(on, it) }
    val change = Change.LogProcess(id, type, on, body.notes, body.ph, body.taste, next, item.name)
    return submit(p, change.describe(), listOf(change))
}

/** Moves a batch to the stage named [AdvanceProcessBody.stage], or the next one. */
suspend fun BatchWiseService.advanceProcess(p: Principal, id: String, body: AdvanceProcessBody): SubmitResult {
    val item = processItem(id)
    val proc = item.process!!
    val target = body.stage?.trim()?.let { name ->
        proc.stages.indexOfFirst { it.name.equals(name, ignoreCase = true) }.takeIf { it >= 0 }
            ?: throw IllegalArgumentException("${item.name} has no stage '$name': ${proc.stages.joinToString { it.name }}")
    } ?: (proc.stage + 1).also { require(it < proc.stages.size) { "${item.name} is at its last stage: finish it with finish_process" } }
    require(target != proc.stage) { "${item.name} is already at ${proc.current.name.lowercase()}" }
    val on = body.date?.let(::requireIsoDate) ?: today()
    val change = Change.AdvanceProcess(id, target, on, quantityOf(body.amount, body.unit, item.quantity), item.name)
    return submit(p, "${item.name}: ${proc.stages[target].name.lowercase()}", listOf(change))
}

suspend fun BatchWiseService.finishProcess(p: Principal, id: String, body: FinishProcessBody): SubmitResult {
    val item = processItem(id)
    body.foodId?.let { require(catalog().food(it) != null) { "no food '$it'; search_foods or add_food first" } }
    val on = body.date?.let(::requireIsoDate) ?: today()
    val change = Change.FinishProcess(
        id, on, body.location?.let(::parseLocation), quantityOf(body.amount, body.unit, item.quantity),
        body.name, body.foodId, body.expires?.let(::requireIsoDate), item.name,
    )
    return submit(p, change.describe(), listOf(change))
}

suspend fun BatchWiseService.discardProcess(p: Principal, id: String, body: DiscardProcessBody): SubmitResult {
    val item = processItem(id, active = false)
    val change = Change.DiscardProcess(id, body.date?.let(::requireIsoDate) ?: today(), body.reason?.trim()?.ifEmpty { null }, item.name)
    return submit(p, change.describe(), listOf(change))
}

/**
 * Whole-item writes that would drop a batch's process keep it. App versions
 * from before processes read items without the field, so an edit made there
 * (a rename, a count) comes back without it; processes only change through
 * their own changes, so nothing else means to remove one.
 */
fun keepProcesses(changes: List<Change>, s: Snapshot): List<Change> {
    val byId = s.data.inventory.filter { it.process != null }.associateBy { it.id }
    if (byId.isEmpty()) return changes
    return changes.map { c ->
        val had = (c as? Change.UpsertInventoryItem)?.takeIf { it.item.process == null }?.let { byId[it.item.id] }
        if (had != null) c.copy(item = c.item.copy(process = had.process)) else c
    }
}
