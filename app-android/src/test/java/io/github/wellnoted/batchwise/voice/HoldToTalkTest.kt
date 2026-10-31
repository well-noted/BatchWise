package io.github.wellnoted.batchwise.voice

import io.github.wellnoted.batchwise.data.memoryStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HoldToTalkTest {
    /** Plays events in order and collects every effect. */
    private fun run(vararg events: HoldEvent): Pair<HoldState, List<HoldEffect>> {
        var state = HoldState()
        val effects = mutableListOf<HoldEffect>()
        events.forEach { e -> val step = HoldToTalk.reduce(state, e); state = step.state; effects += step.effects }
        return state to effects
    }

    private val held = HoldToTalk.MIN_HOLD_MILLIS + 500

    @Test fun `press with the microphone allowed starts listening`() {
        val (s, fx) = run(HoldEvent.Press(true))
        assertEquals(HoldPhase.LISTENING, s.phase)
        assertEquals(listOf<HoldEffect>(HoldEffect.StartListening), fx)
    }

    @Test fun `hold, release and the last words send the message`() {
        val (s, fx) = run(HoldEvent.Press(true), HoldEvent.Release(held), HoldEvent.Heard("add two onions"))
        assertEquals(HoldState(), s)
        assertEquals(listOf(HoldEffect.StartListening, HoldEffect.StopListening, HoldEffect.Send("add two onions")), fx)
    }

    @Test fun `a long pause while holding keeps the words and listens on`() {
        val (s, fx) = run(HoldEvent.Press(true), HoldEvent.Heard("use peppers"), HoldEvent.Release(held), HoldEvent.Heard("instead of broccoli"))
        assertEquals(HoldPhase.IDLE, s.phase)
        assertEquals(
            listOf(HoldEffect.StartListening, HoldEffect.StartListening, HoldEffect.StopListening, HoldEffect.Send("use peppers instead of broccoli")),
            fx,
        )
    }

    @Test fun `sliding away then letting go cancels without sending`() {
        val (s, fx) = run(HoldEvent.Press(true), HoldEvent.Drag(true), HoldEvent.Release(held))
        assertEquals(HoldState(), s)
        assertEquals(listOf(HoldEffect.StartListening, HoldEffect.CancelListening), fx)
    }

    @Test fun `sliding back before letting go keeps the message`() {
        val (_, fx) = run(HoldEvent.Press(true), HoldEvent.Drag(true), HoldEvent.Drag(false), HoldEvent.Release(held))
        assertTrue(HoldEffect.StopListening in fx)
        assertTrue(HoldEffect.CancelListening !in fx)
    }

    @Test fun `a quick tap is a hint, not a message`() {
        val (s, fx) = run(HoldEvent.Press(true), HoldEvent.Release(120))
        assertEquals(HoldState(), s)
        assertEquals(listOf(HoldEffect.StartListening, HoldEffect.CancelListening, HoldEffect.Hint(HoldToTalk.TAP_HINT)), fx)
    }

    @Test fun `first press asks for the microphone and does not listen`() {
        val (s, fx) = run(HoldEvent.Press(false), HoldEvent.Release(200))
        assertEquals(HoldPhase.ASKING_PERMISSION, s.phase)
        assertEquals(listOf<HoldEffect>(HoldEffect.RequestPermission), fx)
    }

    @Test fun `the permission prompt taking the touch does not undo the request`() {
        val (s, _) = run(HoldEvent.Press(false), HoldEvent.Interrupted)
        assertEquals(HoldPhase.ASKING_PERMISSION, s.phase)
    }

    @Test fun `allowing the microphone leaves the person to hold again`() {
        val (s, fx) = run(HoldEvent.Press(false), HoldEvent.PermissionResult(granted = true, canAskAgain = true))
        assertEquals(HoldState(), s)
        assertEquals(HoldEffect.Hint(HoldToTalk.PERMISSION_GRANTED_HINT), fx.last())
    }

    @Test fun `denying once says so plainly, denying for good offers Settings`() {
        val once = run(HoldEvent.Press(false), HoldEvent.PermissionResult(granted = false, canAskAgain = true)).second.last()
        assertEquals(HoldEffect.Problem(HoldToTalk.DENIED_ONCE), once)
        val forGood = run(HoldEvent.Press(false), HoldEvent.PermissionResult(granted = false, canAskAgain = false)).second.last()
        assertEquals(HoldEffect.Problem(HoldToTalk.NO_PERMISSION, openSettings = true), forGood)
    }

    @Test fun `a recognizer failure before any words is reported and ends the hold`() {
        val (s, fx) = run(HoldEvent.Press(true), HoldEvent.Failed("The phone's speech service is busy."))
        assertEquals(HoldState(), s)
        assertEquals(HoldEffect.Problem("The phone's speech service is busy."), fx.last())
    }

    @Test fun `a failure after some words still sends them on release`() {
        val (_, fx) = run(HoldEvent.Press(true), HoldEvent.Heard("two eggs"), HoldEvent.Failed("network"), HoldEvent.Release(held))
        assertEquals(HoldEffect.Send("two eggs"), fx.last())
    }

    @Test fun `empty speech after release says nothing was heard`() {
        val (s, fx) = run(HoldEvent.Press(true), HoldEvent.Release(held), HoldEvent.Heard("  "))
        assertEquals(HoldState(), s)
        assertEquals(HoldEffect.Problem(HoldToTalk.NOTHING_HEARD), fx.last())
    }

    @Test fun `no answer from the recognizer after release times out with what there is`() {
        val none = run(HoldEvent.Press(true), HoldEvent.Release(held), HoldEvent.TimedOut)
        assertEquals(HoldState(), none.first)
        assertEquals(HoldEffect.Problem(HoldToTalk.NOTHING_HEARD), none.second.last())
        val some = run(HoldEvent.Press(true), HoldEvent.Heard("hello"), HoldEvent.Release(held), HoldEvent.Failed("x"))
        assertEquals(HoldEffect.Send("hello"), some.second.last())
    }

    @Test fun `leaving the screen mid-hold cancels the microphone`() {
        val (s, fx) = run(HoldEvent.Press(true), HoldEvent.Interrupted)
        assertEquals(HoldState(), s)
        assertEquals(HoldEffect.CancelListening, fx.last())
    }

    @Test fun `a second press while busy is ignored`() {
        val (s, fx) = run(HoldEvent.Press(true), HoldEvent.Release(held), HoldEvent.Press(true))
        assertEquals(HoldPhase.FINISHING, s.phase)
        assertEquals(2, fx.size)
    }
}

class VoiceEnginesTest {
    private val none = emptySet<Pair<VoiceCapability, VoiceVendor>>()

    @Test fun `defaults use the phone and the new hold to talk`() {
        val p = VoicePrefs()
        assertEquals(false, p.oldSheet)
        assertEquals(VoiceSelection(), VoiceEngines.resolve(p, { true }, setOf(VoiceCapability.SPEECH_TO_TEXT to VoiceVendor.OPENAI)))
    }

    @Test fun `a cloud choice without a key falls back to the phone and says why`() {
        val sel = VoiceEngines.resolve(VoicePrefs(stt = VoiceVendor.OPENAI, tts = VoiceVendor.GOOGLE), { false })
        assertEquals(null, sel.stt)
        assertEquals(null, sel.tts)
        assertEquals(2, sel.notes.size)
        assertTrue("No OpenAI key" in sel.notes[0])
    }

    @Test fun `a cloud choice with a key but no connection in this build still uses the phone`() {
        val sel = VoiceEngines.resolve(VoicePrefs(stt = VoiceVendor.OPENAI), { true }, none)
        assertEquals(null, sel.stt)
        assertTrue("isn't connected" in sel.notes.single())
    }

    @Test fun `a connected cloud engine with a key is used`() {
        val on = setOf(VoiceCapability.SPEECH_TO_TEXT to VoiceVendor.OPENAI, VoiceCapability.TEXT_TO_SPEECH to VoiceVendor.GOOGLE)
        val sel = VoiceEngines.resolve(VoicePrefs(stt = VoiceVendor.OPENAI, tts = VoiceVendor.GOOGLE), { it == VoiceVendor.OPENAI || it == VoiceVendor.GOOGLE }, on)
        assertEquals(VoiceVendor.OPENAI, sel.stt)
        assertEquals(VoiceVendor.GOOGLE, sel.tts)
        assertEquals(emptyList(), sel.notes)
    }

    @Test fun `realtime is only considered when switched on`() {
        val on = setOf(VoiceCapability.REALTIME to VoiceVendor.OPENAI)
        assertEquals(null, VoiceEngines.resolve(VoicePrefs(realtime = false), { true }, on).realtime)
        assertEquals(VoiceVendor.OPENAI, VoiceEngines.resolve(VoicePrefs(realtime = true), { true }, on).realtime)
    }

    @Test fun `nothing is connected yet in this build`() {
        assertTrue(VoiceEngines.IMPLEMENTED.isEmpty())
        val sel = VoiceEngines.resolve(VoicePrefs(stt = VoiceVendor.OPENAI, tts = VoiceVendor.OPENAI, realtime = true), { true })
        assertEquals(VoiceSelection(notes = sel.notes), sel)
    }

    @Test fun `anthropic offers no speech`() {
        val a = VoiceVendor.ANTHROPIC
        assertTrue(!a.speechToText && !a.textToSpeech && !a.realtime)
    }

    @Test fun `prefs round-trip and unusable stored vendors are dropped`() {
        val store = memoryStore()
        assertEquals(VoicePrefs(), VoicePrefs.load(store))
        val p = VoicePrefs(oldSheet = true, stt = VoiceVendor.GOOGLE, tts = VoiceVendor.OPENAI, realtime = true, realtimeVendor = VoiceVendor.GOOGLE)
        VoicePrefs.save(store, p)
        assertEquals(p, VoicePrefs.load(store))
        store.setMeta("voice_stt", "ANTHROPIC")
        store.setMeta("voice_tts", "NOPE")
        val loaded = VoicePrefs.load(store)
        assertEquals(null, loaded.stt)
        assertEquals(null, loaded.tts)
    }
}
