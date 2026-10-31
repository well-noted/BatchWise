package io.github.wellnoted.batchwise.voice

/**
 * The press-and-hold mic as a pure state machine: no Android, no clock. The button feeds it
 * [HoldEvent]s and carries out the [HoldEffect]s it returns, so every rule about holding,
 * releasing, sliding away and the permission prompt is testable on the JVM.
 */
enum class HoldPhase {
    IDLE,
    /** The permission prompt is up; the finger has already been taken off by then. */
    ASKING_PERMISSION,
    /** The finger is down. */
    LISTENING,
    /** Released; waiting for the recognizer's last words. */
    FINISHING,
}

data class HoldState(
    val phase: HoldPhase = HoldPhase.IDLE,
    /** The finger has slid far enough away that letting go throws the message away. */
    val willCancel: Boolean = false,
    /** Words from earlier stretches of this hold; the recognizer ends itself on a long pause and is restarted. */
    val pending: String = "",
    /** The recognizer is running now. False after it has stopped by itself or failed while the finger is still down. */
    val recognizerLive: Boolean = false,
)

sealed interface HoldEvent {
    /** Finger down. [hasPermission] is whether the microphone is already allowed. */
    data class Press(val hasPermission: Boolean) : HoldEvent
    /** Finger moved: [away] is true when it is far enough off the button to cancel. */
    data class Drag(val away: Boolean) : HoldEvent
    /** Finger up (or the gesture was cancelled by the system), after [heldMillis]. */
    data class Release(val heldMillis: Long) : HoldEvent
    data class PermissionResult(val granted: Boolean, val canAskAgain: Boolean) : HoldEvent
    /** The recognizer finished a phrase. */
    data class Heard(val text: String) : HoldEvent
    /** The recognizer failed, with a sentence for the person. */
    data class Failed(val message: String) : HoldEvent
    /** Released but the recognizer never answered. */
    data object TimedOut : HoldEvent
    /** The screen went away or the app was backgrounded. */
    data object Interrupted : HoldEvent
}

sealed interface HoldEffect {
    data object RequestPermission : HoldEffect
    data object StartListening : HoldEffect
    /** Stop the microphone; the last words still arrive as [HoldEvent.Heard]. */
    data object StopListening : HoldEffect
    /** Stop and throw away whatever was heard. */
    data object CancelListening : HoldEffect
    data class Send(val text: String) : HoldEffect
    /** Something to tell the person; [openSettings] adds an "Allow in Settings" button. */
    data class Problem(val message: String, val openSettings: Boolean = false) : HoldEffect
    /** A short nudge, not an error. */
    data class Hint(val message: String) : HoldEffect
}

data class HoldStep(val state: HoldState, val effects: List<HoldEffect> = emptyList())

object HoldToTalk {
    /** Shorter than this is a tap, not a hold. */
    const val MIN_HOLD_MILLIS = 350L
    /** How long to wait for the recognizer after release before using what we have. */
    const val FINISH_TIMEOUT_MILLIS = 4_000L

    const val TAP_HINT = "Press and hold the mic to talk, then let go to send."
    const val NO_PERMISSION = "BatchWise needs the microphone to hear you. You can still type, or allow it in Settings."
    const val PERMISSION_GRANTED_HINT = "Microphone allowed. Press and hold the mic to talk."
    const val DENIED_ONCE = "Without the microphone BatchWise can't hear you. Press the mic again to be asked once more, or type instead."
    const val NOTHING_HEARD = "Didn't catch anything. Hold the mic and try again."

    fun reduce(state: HoldState, event: HoldEvent): HoldStep = when (event) {
        is HoldEvent.Press -> when {
            state.phase != HoldPhase.IDLE -> HoldStep(state)
            !event.hasPermission -> HoldStep(HoldState(HoldPhase.ASKING_PERMISSION), listOf(HoldEffect.RequestPermission))
            else -> HoldStep(HoldState(HoldPhase.LISTENING, recognizerLive = true), listOf(HoldEffect.StartListening))
        }

        is HoldEvent.Drag ->
            if (state.phase == HoldPhase.LISTENING) HoldStep(state.copy(willCancel = event.away)) else HoldStep(state)

        is HoldEvent.Release -> release(state, event.heldMillis)

        is HoldEvent.PermissionResult ->
            if (state.phase != HoldPhase.ASKING_PERMISSION) HoldStep(state)
            else if (event.granted) HoldStep(HoldState(), listOf(HoldEffect.Hint(PERMISSION_GRANTED_HINT)))
            else HoldStep(HoldState(), listOf(if (event.canAskAgain) HoldEffect.Problem(DENIED_ONCE) else HoldEffect.Problem(NO_PERMISSION, openSettings = true)))

        is HoldEvent.Heard -> heard(state, event.text)

        is HoldEvent.Failed -> when (state.phase) {
            // Still holding and already have words: keep them, and send them on release.
            HoldPhase.LISTENING ->
                if (state.pending.isNotBlank()) HoldStep(state.copy(recognizerLive = false))
                else HoldStep(HoldState(), listOf(HoldEffect.Problem(event.message)))
            HoldPhase.FINISHING ->
                if (state.pending.isNotBlank()) HoldStep(HoldState(), listOf(HoldEffect.Send(state.pending.trim())))
                else HoldStep(HoldState(), listOf(HoldEffect.Problem(event.message)))
            else -> HoldStep(state)
        }

        HoldEvent.TimedOut ->
            if (state.phase != HoldPhase.FINISHING) HoldStep(state)
            else if (state.pending.isNotBlank()) HoldStep(HoldState(), listOf(HoldEffect.CancelListening, HoldEffect.Send(state.pending.trim())))
            else HoldStep(HoldState(), listOf(HoldEffect.CancelListening, HoldEffect.Problem(NOTHING_HEARD)))

        HoldEvent.Interrupted ->
            if (state.phase == HoldPhase.LISTENING || state.phase == HoldPhase.FINISHING) HoldStep(HoldState(), listOf(HoldEffect.CancelListening))
            else HoldStep(state)
    }

    private fun release(state: HoldState, heldMillis: Long): HoldStep {
        if (state.phase != HoldPhase.LISTENING) return HoldStep(state)
        if (state.willCancel) return HoldStep(HoldState(), listOf(HoldEffect.CancelListening))
        if (heldMillis < MIN_HOLD_MILLIS) return HoldStep(HoldState(), listOf(HoldEffect.CancelListening, HoldEffect.Hint(TAP_HINT)))
        if (!state.recognizerLive) {
            val text = state.pending.trim()
            return if (text.isNotEmpty()) HoldStep(HoldState(), listOf(HoldEffect.Send(text)))
            else HoldStep(HoldState(), listOf(HoldEffect.Problem(NOTHING_HEARD)))
        }
        return HoldStep(state.copy(phase = HoldPhase.FINISHING, willCancel = false), listOf(HoldEffect.StopListening))
    }

    private fun heard(state: HoldState, text: String): HoldStep = when (state.phase) {
        // The recognizer ended itself on a pause while the finger is down: keep the words and listen on.
        HoldPhase.LISTENING -> HoldStep(
            state.copy(pending = join(state.pending, text), recognizerLive = true),
            listOf(HoldEffect.StartListening),
        )
        HoldPhase.FINISHING -> {
            val all = join(state.pending, text)
            if (all.isNotEmpty()) HoldStep(HoldState(), listOf(HoldEffect.Send(all)))
            else HoldStep(HoldState(), listOf(HoldEffect.Problem(NOTHING_HEARD)))
        }
        else -> HoldStep(state)
    }

    private fun join(a: String, b: String) = listOf(a.trim(), b.trim()).filter { it.isNotEmpty() }.joinToString(" ")
}
