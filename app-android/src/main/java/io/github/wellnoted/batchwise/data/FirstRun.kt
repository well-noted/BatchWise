package io.github.wellnoted.batchwise.data

/** The screens of the first-time setup, in order. */
enum class WizardStep(
    val title: String,
    /** Whether the screen has its own Skip. Welcome and Done are never skipped on their own. */
    val skippable: Boolean,
    /** Where to find the same thing later in Settings, shown on the last screen when it was skipped. */
    val whereLater: String,
) {
    WELCOME("Welcome", false, ""),
    SERVER("Your household", true, "Settings → Sync and history → Server sync"),
    PEOPLE("Who's eating", true, "Settings → Household"),
    CALORIES("Units and calories", true, "Settings → Display → Measurements, and Settings → Household → a person"),
    DAY("Your day and food", true, "Settings → Household → a person (plan type, allergies and diets)"),
    KITCHEN("Your kitchen", true, "Settings \u2192 Kitchen and prep \u2192 Your kitchen"),
    TOUR("A quick tour", true, ""),
    DONE("All set", false, ""),
}

/**
 * Where someone is in the setup wizard and what they skipped. Pure and
 * immutable: every move returns a new flow.
 */
data class WizardFlow(val step: WizardStep = WizardStep.WELCOME, val skipped: Set<WizardStep> = emptySet()) {
    val isFirst get() = step == WizardStep.entries.first()
    val isLast get() = step == WizardStep.entries.last()

    /** 1-based position among the screens before the last, for "Step 2 of 6". */
    val position get() = step.ordinal + 1
    val count get() = WizardStep.entries.size - 1

    /** Moves on after the step was done; a step done again after being skipped is no longer counted as skipped. */
    fun next(): WizardFlow =
        if (isLast) this else copy(step = WizardStep.entries[step.ordinal + 1], skipped = skipped - step)

    /** Moves on without doing the step. Steps that can't be skipped just move on. */
    fun skip(): WizardFlow =
        if (isLast) this else copy(step = WizardStep.entries[step.ordinal + 1], skipped = if (step.skippable) skipped + step else skipped)

    fun back(): WizardFlow = if (isFirst) this else copy(step = WizardStep.entries[step.ordinal - 1])

    /** What was skipped, in the order of the screens, for the last screen's "Still to do". */
    fun leftForLater(): List<WizardStep> = WizardStep.entries.filter { it in skipped && it.whereLater.isNotEmpty() }
}

/** How setup ended on this phone. */
enum class FirstRunStatus {
    /** The wizard was shown and not finished yet: it comes back, in case the app was closed halfway. */
    STARTED,
    FINISHED,
    /** "Skip setup" was tapped. */
    DISMISSED,
    /** The phone already had a household, recipes or a server when the wizard first came up (an upgrade). */
    EXISTING,
}

/** What the phone already holds, to tell a new install from an upgrade. */
data class FirstRunEvidence(val people: Int, val serverConfigured: Boolean, val recipes: Long) {
    val existing get() = people > 0 || serverConfigured || recipes > 0
}

/** Whether to show the setup wizard on launch, and the one place its state is kept (on this phone, never synced). */
object FirstRun {
    const val META = "first_run"

    /** Called once per launch. [status] is what was saved before, null if nothing. */
    fun shouldShow(status: FirstRunStatus?, evidence: FirstRunEvidence): Boolean = when (status) {
        FirstRunStatus.STARTED -> true
        null -> !evidence.existing
        else -> false
    }

    /** The status to save when the wizard isn't shown: an upgrade is remembered, so it can't come back later. */
    fun statusToRecord(status: FirstRunStatus?, evidence: FirstRunEvidence): FirstRunStatus? =
        if (status == null && evidence.existing) FirstRunStatus.EXISTING else null

    fun status(store: Store): FirstRunStatus? =
        store.meta(META)?.let { s -> FirstRunStatus.entries.firstOrNull { it.name == s } }

    fun record(store: Store, status: FirstRunStatus) = store.setMeta(META, status.name)

    fun evidence(store: Store) = FirstRunEvidence(
        people = store.household()?.people?.size ?: 0,
        serverConfigured = !store.meta(SyncClient.META_URL).isNullOrBlank() && !store.meta(SyncClient.META_TOKEN).isNullOrBlank(),
        recipes = store.recipeCount(),
    )

    /**
     * Decides for this launch: whether to show the wizard, remembering a
     * started wizard or an upgrade as it goes.
     */
    fun decide(store: Store): Boolean {
        val status = status(store)
        val evidence = evidence(store)
        val show = shouldShow(status, evidence)
        if (show && status == null) record(store, FirstRunStatus.STARTED)
        statusToRecord(status, evidence)?.let { record(store, it) }
        return show
    }
}
