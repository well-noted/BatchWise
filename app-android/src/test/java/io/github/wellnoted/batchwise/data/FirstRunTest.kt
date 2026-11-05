package io.github.wellnoted.batchwise.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FirstRunTest {
    private val fresh = FirstRunEvidence(people = 0, serverConfigured = false, recipes = 0)

    @Test fun `a new install shows the wizard`() {
        assertTrue(FirstRun.shouldShow(null, fresh))
    }

    @Test fun `an upgrade with people, a server or recipes does not`() {
        assertFalse(FirstRun.shouldShow(null, fresh.copy(people = 2)))
        assertFalse(FirstRun.shouldShow(null, fresh.copy(serverConfigured = true)))
        assertFalse(FirstRun.shouldShow(null, fresh.copy(recipes = 12)))
    }

    @Test fun `an upgrade is remembered so the wizard can't come back later`() {
        assertEquals(FirstRunStatus.EXISTING, FirstRun.statusToRecord(null, fresh.copy(people = 1)))
        assertNull(FirstRun.statusToRecord(null, fresh))
        assertNull(FirstRun.statusToRecord(FirstRunStatus.FINISHED, fresh.copy(people = 1)))
    }

    @Test fun `finished, dismissed and existing never show again`() {
        for (s in listOf(FirstRunStatus.FINISHED, FirstRunStatus.DISMISSED, FirstRunStatus.EXISTING)) {
            assertFalse(FirstRun.shouldShow(s, fresh), s.name)
        }
    }

    @Test fun `a started wizard comes back even after setup made a household or joined a server`() {
        val midway = fresh.copy(people = 1, serverConfigured = true, recipes = 40)
        assertTrue(FirstRun.shouldShow(FirstRunStatus.STARTED, midway))
    }

    @Test fun `steps go in order and Next clears an earlier skip`() {
        var f = WizardFlow()
        assertTrue(f.isFirst)
        f = f.next()
        assertEquals(WizardStep.SERVER, f.step)
        f = f.skip()
        assertEquals(setOf(WizardStep.SERVER), f.skipped)
        f = f.back().next()
        assertTrue(f.skipped.isEmpty())
    }

    @Test fun `skipping every step still reaches the end, with all of them left for later`() {
        var f = WizardFlow().next()
        while (!f.isLast) f = f.skip()
        assertEquals(WizardStep.DONE, f.step)
        assertEquals(listOf(WizardStep.SERVER, WizardStep.PEOPLE, WizardStep.CALORIES, WizardStep.DAY, WizardStep.KITCHEN), f.leftForLater())
    }

    @Test fun `welcome can't be marked skipped and the flow stops at the end`() {
        val f = WizardFlow().skip()
        assertTrue(f.skipped.isEmpty())
        val end = WizardFlow(WizardStep.DONE)
        assertEquals(end, end.next())
        assertEquals(end, end.skip())
        assertEquals(WizardFlow(), WizardFlow().back())
    }

    @Test fun `progress counts the screens before the last`() {
        assertEquals(1, WizardFlow().position)
        assertEquals(7, WizardFlow().count)
        assertEquals(7, WizardFlow(WizardStep.TOUR).position)
    }
}
