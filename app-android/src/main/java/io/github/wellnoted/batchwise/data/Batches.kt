package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.ProcessLogKind
import io.github.wellnoted.batchwise.core.inventory.ProcessSpec
import io.github.wellnoted.batchwise.core.inventory.ProcessStage
import io.github.wellnoted.batchwise.core.inventory.ProcessStatus
import io.github.wellnoted.batchwise.core.inventory.ProcessStep
import io.github.wellnoted.batchwise.core.inventory.Processes
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.Quantity

/**
 * Things in progress: ferments, cures, sprouts, a sourdough starter. Each is
 * an inventory item carrying core's [io.github.wellnoted.batchwise.core.inventory.Process];
 * this turns taps into its changes.
 */
object Batches {
    /** What needs doing today: due checks and feeds, batches to move on, anything past its longest time. */
    fun attention(store: Store, today: IsoDate): List<ProcessStatus> = Processes.attention(store.inventory(), today)

    fun list(store: Store, today: IsoDate, includeFinished: Boolean = false): List<ProcessStatus> = Processes.list(store.inventory(), today, includeFinished)

    fun item(store: Store, id: String): InventoryItem? = store.inventory().firstOrNull { it.id == id && it.process != null }

    /**
     * Something with no template: one stage of [minDays] to [maxDays] days on
     * the counter, checked every [checkEveryDays] days from [minDays], then
     * kept for [keepDays] in the fridge. Enough for kimchi, hot sauce or a cure.
     */
    fun custom(kind: String, minDays: Int, maxDays: Int?, checkEveryDays: Int?, keepDays: Int?, location: StorageLocation = StorageLocation.OTHER): ProcessSpec =
        ProcessSpec(
            kind = kind.trim(),
            stages = listOf(ProcessStage("Ferment", minDays = minDays, maxDays = maxDays?.coerceAtLeast(minDays), location = location, checkEveryDays = checkEveryDays, check = "Taste it")),
            keepDays = keepDays, finishLocation = StorageLocation.FRIDGE,
        )

    fun startChange(spec: ProcessSpec, name: String, on: IsoDate, vessel: String? = null, notes: String? = null, recipeId: String? = null, quantity: Quantity? = null): Change.StartProcess =
        Change.StartProcess(Processes.start(spec, Kitchen.newId(), name, on, quantity, vessel, notes, recipeId))

    /** A log line: a check (with how it tastes, pH, and when to look again), a feed or a note. */
    fun logChange(item: InventoryItem, kind: ProcessLogKind, on: IsoDate, notes: String? = null, taste: String? = null, ph: Double? = null, againInDays: Int? = null): Change =
        Change.LogProcess(item.id, kind, on, notes, ph, taste, againInDays?.let { IsoDates.plusDays(on, it) }, item.name)

    fun advanceChange(item: InventoryItem, stage: Int, on: IsoDate): Change = Change.AdvanceProcess(item.id, stage, on, name = item.name)

    fun finishChange(item: InventoryItem, on: IsoDate, location: StorageLocation? = null, quantity: Quantity? = null): Change =
        Change.FinishProcess(item.id, on, location, quantity, name = item.name)

    fun discardChange(item: InventoryItem, on: IsoDate, reason: String? = null): Change = Change.DiscardProcess(item.id, on, reason, item.name)

    /** The one-tap answer to what's due: logged as done, moved on, or finished. */
    fun doNext(item: InventoryItem, status: ProcessStatus, on: IsoDate): Change? = when (status.next?.step) {
        ProcessStep.CHECK -> logChange(item, ProcessLogKind.CHECK, on)
        ProcessStep.FEED -> logChange(item, ProcessLogKind.FEED, on)
        ProcessStep.ADVANCE -> advanceChange(item, status.stageIndex + 1, on)
        ProcessStep.FINISH -> finishChange(item, on)
        null -> if (status.pastLongest) {
            if (status.nextStage != null) advanceChange(item, status.stageIndex + 1, on) else finishChange(item, on)
        } else null
    }

    /** The button for [doNext]: "Checked", "Fed", "Move on", "Finish". */
    fun doNextLabel(status: ProcessStatus): String? = when (status.next?.step) {
        ProcessStep.CHECK -> "Checked"
        ProcessStep.FEED -> "Fed"
        ProcessStep.ADVANCE -> "Move on"
        ProcessStep.FINISH -> "Finish"
        null -> if (status.pastLongest) (if (status.nextStage != null) "Move on" else "Finish") else null
    }
}
