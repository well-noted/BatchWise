package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.planning.GeneratedPlan
import io.github.wellnoted.batchwise.core.planning.PlanRequest
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import io.github.wellnoted.batchwise.core.planning.PlanGenerator as CorePlanGenerator

/**
 * Create plan on this phone: core's generator over this device's library and
 * plan, plus the wizard's last answers so the next run starts where it left off.
 */
object PlanGenerator {
    private const val META_LAST = "plan_last_request"

    /** Where earlier builds kept dislikes, before they were household data. */
    private const val META_DISLIKES = "plan_dislikes"

    /** The last request, so the wizard starts where it left off. */
    fun lastRequest(store: Store): PlanRequest? = store.meta(META_LAST)?.let { runCatching { AppJson.decodeFromString(PlanRequest.serializer(), it) }.getOrNull() }

    /** Household dislikes: words that rule a recipe out. Synced, like the rest of the household. */
    fun dislikes(store: Store): List<String> = store.household()?.dislikes.orEmpty()

    /** Saves dislikes as one undoable, synced change. Nothing is logged when they're unchanged. */
    fun setDislikes(store: Store, words: List<String>): Long? {
        if (Household.cleanDislikes(words) == dislikes(store)) return null
        return store.commit("Set dislikes", listOf(Change.SetDislikes(words)))
    }

    /**
     * Earlier builds kept dislikes on the phone only. Merges them into the household's
     * (keeping any that synced from another device), once, then forgets the local copy.
     */
    fun migrateLocalDislikes(store: Store) {
        val raw = store.meta(META_DISLIKES)?.takeIf { it.isNotBlank() } ?: return
        val words = runCatching { AppJson.decodeFromString(ListSerializer(String.serializer()), raw) }.getOrNull().orEmpty()
        if (words.isNotEmpty()) setDislikes(store, dislikes(store) + words)
        store.setMeta(META_DISLIKES, "")
    }

    fun generate(store: Store, catalog: AppCatalog, req: PlanRequest): GeneratedPlan {
        store.setMeta(META_LAST, AppJson.encodeToString(PlanRequest.serializer(), req))
        if (req.days.isEmpty()) return GeneratedPlan(emptyList(), listOf("Pick at least one day."))
        val days = req.days.sorted()
        return CorePlanGenerator.generate(
            store.summaries(), store::recipe, catalog, store.household() ?: Household(), store.favorites(),
            store.planEntries(days.first(), days.last()),
            CorePlanGenerator.recentWindow(days)?.let { (f, t) -> store.planEntries(f, t) }.orEmpty(),
            req,
        )
    }

    /** Saves the plan as one undoable change. */
    fun save(store: Store, plan: GeneratedPlan): Long? = if (plan.chunks.isEmpty()) null else store.commit(plan.summary(), plan.changes())
}
