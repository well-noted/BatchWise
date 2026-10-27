package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.BatchWiseService
import io.github.wellnoted.batchwise.server.Config
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.foods.UsdaDatabase as ServerUsda
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Approve and Dismiss on a proposal's card, Undo, and the approve-automatically switch, against the real server. */
class ProposalsTest {
    private val token = "bw_test_device_token"
    private val dir = Files.createTempDirectory("bw-proposals")
    private val service: BatchWiseService = run {
        buildFoodsDb(dir.resolve("foods.sqlite"))
        BatchWiseService(FileStore(dir), ServerUsda.open(dir.resolve("foods.sqlite")))
    }
    private val port = ServerSocket(0).use { it.localPort }
    private val engine = run {
        val config = Config(dir, "127.0.0.1", port, listOf("localhost", "127.0.0.1"), token, false, dir.resolve("foods.sqlite"), null, "Test")
        embeddedServer(CIO, host = "127.0.0.1", port = port) { batchWiseModule(service, config, PageFetcher(false)) }.start(wait = false)
    }
    private val agent = Principal("agent", "claude", Tokens.DEFAULT_AGENT_SCOPES, admin = false)
    private val soup = Recipe("soup", "Soup", 4.0, listOf(RecipeIngredient("Lentils", quantity = 400.0, unit = MeasureUnit.G)))

    @AfterTest
    fun stop() = engine.stop(100, 500)

    /** A phone connected to the test server and synced, the way the app sets one up. */
    private fun phone(): Store {
        val store = memoryStoreAt("2026-10-19T12:00:00Z")
        store.setMeta(SyncClient.META_URL, "http://127.0.0.1:$port")
        store.setMeta(SyncClient.META_TOKEN, token)
        store.commit("Set up", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertRecipe(soup)))
        SyncClient.configured(store)!!.sync()
        return store
    }

    private fun propose(title: String): String = runBlocking {
        service.submit(agent, "Rename to $title", listOf(Change.UpsertRecipe(soup.copy(title = title)))).proposalId!!
    }

    @Test
    fun approveFromTheCardAppliesItHereAndUndoPutsItBack() {
        val phone = phone()
        val id = propose("Agent soup")
        SyncClient.configured(phone)!!.sync()
        assertEquals(listOf(id), SyncClient.pending(phone).map { it.id }, "the card shows")

        val approved = Proposals.decide(phone, id, approve = true)
        assertEquals(Proposals.Outcome.Done(approved = true, onPhone = true), approved)
        assertEquals("Agent soup", phone.recipe("soup")!!.title)
        assertTrue(SyncClient.pending(phone).isEmpty(), "the card goes")

        // Undo in the snackbar: the change is reversed and it waits again.
        assertEquals(null, Proposals.undo(phone, id))
        assertEquals("Soup", phone.recipe("soup")!!.title)
        assertEquals(listOf(id), SyncClient.pending(phone).map { it.id })
    }

    @Test
    fun dismissFromTheCardLeavesTheDataAndUndoBringsItBack() {
        val phone = phone()
        val id = propose("Agent soup")
        SyncClient.configured(phone)!!.sync()

        assertEquals(Proposals.Outcome.Done(approved = false, onPhone = true), Proposals.decide(phone, id, approve = false))
        assertEquals("Soup", phone.recipe("soup")!!.title)
        assertTrue(SyncClient.pending(phone).isEmpty())

        assertEquals(null, Proposals.undo(phone, id))
        assertEquals(listOf(id), SyncClient.pending(phone).map { it.id })
        // Decided on another phone first: the card just goes.
        Proposals.decide(phone, id, approve = false)
        assertEquals(Proposals.Outcome.AlreadyDecided, Proposals.decide(phone, id, approve = true))
    }

    @Test
    fun aProposalThatChangedSinceSaysSoAndCanBeApprovedAnyway() {
        val phone = phone()
        val id = propose("Agent soup")
        phone.commit("Rename soup", listOf(Change.UpsertRecipe(soup.copy(title = "My soup"))))
        SyncClient.configured(phone)!!.sync()

        val conflict = Proposals.decide(phone, id, approve = true)
        assertIs<Proposals.Outcome.Conflict>(conflict)
        assertTrue(conflict.message.startsWith("Changed since it was suggested") && "Rename soup" in conflict.message, conflict.message)
        assertEquals("My soup", phone.recipe("soup")!!.title, "nothing applied")

        assertIs<Proposals.Outcome.Done>(Proposals.decide(phone, id, approve = true, force = true))
        assertEquals("Agent soup", phone.recipe("soup")!!.title)
    }

    @Test
    fun theSwitchReachesTheServerAndOffersTheOnesWaiting() {
        val phone = phone()
        val waiting = propose("Agent soup")

        Proposals.setAutoApprove(phone, true)
        SyncClient.configured(phone)!!.sync()
        assertTrue(Proposals.autoApprove(phone))
        assertTrue(service.snapshot.data.household.autoApprove)
        // From now on the agent's writes apply on their own.
        assertEquals("applied", runBlocking { service.submit(agent, "Add stew", listOf(Change.UpsertRecipe(soup.copy(id = "stew", title = "Stew")))) }.status)
        SyncClient.configured(phone)!!.sync()
        assertEquals("Stew", phone.recipe("stew")!!.title)

        // The one from before still waits until it's approved with the offer.
        assertEquals(listOf(waiting), SyncClient.pending(phone).map { it.id })
        assertEquals(1 to 1, Proposals.approveAll(phone))
        assertTrue(SyncClient.pending(phone).isEmpty())
        assertEquals("Agent soup", phone.recipe("soup")!!.title)
    }
}
