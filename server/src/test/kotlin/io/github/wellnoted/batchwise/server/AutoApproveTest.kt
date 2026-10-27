package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.store.ProposalStatus
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The household's "approve assistants' changes automatically" switch, and deciding proposals. */
class AutoApproveTest {
    private val phone = Principal.admin("phone", "phone")
    private val agent = Principal("agent", "claude", Tokens.DEFAULT_AGENT_SCOPES, admin = false)
    private val soup = Recipe("soup", "Soup", 4.0, listOf(RecipeIngredient("Lentils", quantity = 400.0, unit = MeasureUnit.G)))

    private fun service() = BatchWiseService(FileStore(Files.createTempDirectory("bw-auto"))).also {
        runBlocking { it.submit(phone, "seed", listOf(Change.UpsertRecipe(soup))) }
    }

    private fun rename(title: String) = listOf(Change.UpsertRecipe(soup.copy(title = title)))

    @Test
    fun aProposingAgentsWriteIsProposedWhenOffAndAppliedWhenOn() = runBlocking<Unit> {
        val s = service()
        val off = s.submit(agent, "Rename", rename("Agent soup"))
        assertEquals("proposed", off.status)
        assertEquals("Soup", s.recipe("soup").title)

        s.submit(phone, "Approve automatically", listOf(Change.SetAutoApprove(true)))
        val on = s.submit(agent, "Rename again", rename("Auto soup"))
        assertEquals("applied", on.status)
        assertEquals("Auto soup", s.recipe("soup").title)
        // Audited under the agent, and undoable like any change.
        val event = s.store.auditEvent(on.auditId!!)!!
        assertEquals("claude", event.actorName)
        s.undo(phone, on.auditId!!)
        assertEquals("Soup", s.recipe("soup").title)
        // What was already waiting stays waiting until someone decides it.
        assertEquals(ProposalStatus.PENDING, s.store.proposals.single { it.id == off.proposalId }.status)

        // Changes that always ask (prices read off a receipt) apply too.
        assertEquals("applied", s.submit(agent, "Prices", rename("Priced soup"), alwaysPropose = true).status)

        s.submit(phone, "Ask again", listOf(Change.SetAutoApprove(false)))
        assertEquals("proposed", s.submit(agent, "Rename", rename("Late soup")).status)
    }

    @Test
    fun onlyAHouseholdDeviceCanSwitchIt() = runBlocking<Unit> {
        val s = service()
        assertFailsWith<ForbiddenException> { s.submit(agent, "sneaky", listOf(Change.SetAutoApprove(true))) }
        s.submit(phone, "on", listOf(Change.SetAutoApprove(true)))
        assertFailsWith<ForbiddenException> { s.submit(agent, "sneaky", listOf(Change.SetAutoApprove(false))) }
        assertTrue(s.snapshot.data.household.autoApprove)
    }

    @Test
    fun approvingAfterALaterEditIsAConflictUnlessForced() = runBlocking<Unit> {
        val s = service()
        val p = s.submit(agent, "Rename", rename("Agent soup")).proposalId!!
        s.submit(phone, "Person renames", rename("Mine"))
        val e = assertFailsWith<ConflictException> { s.decide(phone, p, approve = true) }
        assertTrue(e.message!!.contains("Person renames"), e.message)
        assertEquals(ProposalStatus.PENDING, s.store.proposals.single { it.id == p }.status)
        s.decide(phone, p, approve = true, force = true)
        assertEquals("Agent soup", s.recipe("soup").title)
    }

    @Test
    fun aDecisionCanBeTakenBack() = runBlocking<Unit> {
        val s = service()
        val p = s.submit(agent, "Rename", rename("Agent soup")).proposalId!!

        val approved = s.decide(phone, p, approve = true)
        assertNotNull(approved.auditId)
        assertEquals("Agent soup", s.recipe("soup").title)
        assertEquals(ProposalStatus.PENDING, s.reopen(phone, p).status)
        assertEquals("Soup", s.recipe("soup").title)

        s.decide(phone, p, approve = false)
        assertEquals(ProposalStatus.PENDING, s.reopen(phone, p).status)
        // Still approvable after both: the undo of its own approval isn't someone else's edit.
        s.decide(phone, p, approve = true)
        assertEquals("Agent soup", s.recipe("soup").title)
        assertFailsWith<ForbiddenException> { s.reopen(agent, p) }
    }
}
