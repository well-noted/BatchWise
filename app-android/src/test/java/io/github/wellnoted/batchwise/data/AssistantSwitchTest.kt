package io.github.wellnoted.batchwise.data

import com.sun.net.httpserver.HttpServer
import io.github.wellnoted.batchwise.agent.AgentMode
import io.github.wellnoted.batchwise.agent.AgentSession
import io.github.wellnoted.batchwise.agent.BridgeTurnRequest
import io.github.wellnoted.batchwise.agent.ChatItem
import io.github.wellnoted.batchwise.agent.ChatProvider
import io.github.wellnoted.batchwise.agent.Choice
import io.github.wellnoted.batchwise.agent.ModelInfo
import io.github.wellnoted.batchwise.agent.Part
import io.github.wellnoted.batchwise.agent.ProviderKind
import io.github.wellnoted.batchwise.agent.Reply
import io.github.wellnoted.batchwise.agent.Role
import io.github.wellnoted.batchwise.agent.Stop
import io.github.wellnoted.batchwise.agent.ToolSpec
import io.github.wellnoted.batchwise.agent.Turn
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Answers every message with a fixed text, and records the model and history it was sent. */
private class EchoProvider(override val kind: ProviderKind) : ChatProvider {
    val calls = mutableListOf<Pair<String, List<Turn>>>()
    override fun send(model: String, system: String, history: List<Turn>, tools: List<ToolSpec>): Reply {
        calls += model to history.toList()
        return Reply(Turn(Role.ASSISTANT, listOf(Part.Text("${kind.label} says hi")), native = "raw", nativeModel = model), Stop.END)
    }
    override fun models() = listOf(ModelInfo("m1", "M1"))
}

class AssistantSwitchTest {
    @Test
    fun switchingModelKeepsTheChatAndSwitchingProviderCarriesItOverAsText() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val claude = EchoProvider(ProviderKind.CLAUDE)
        val openai = EchoProvider(ProviderKind.OPENAI)
        val session = AgentSession(store, catalog, Matching(store, catalog)) { _, k -> Result.success(if (k == ProviderKind.CLAUDE) claude else openai) }

        session.send("one", emptyList(), emptyList())
        assertEquals("claude-opus-5-5", claude.calls.last().first)
        session.choose(Choice(AgentMode.API, "CLAUDE", "claude-haiku-5-5"))
        session.send("two", emptyList(), emptyList())
        assertEquals("claude-haiku-5-5", claude.calls.last().first)
        assertEquals(3, claude.calls.last().second.size, "same conversation: one, reply, two")
        assertEquals("raw", claude.calls.last().second[1].native)

        session.choose(Choice(AgentMode.API, "OPENAI", "gpt-test"))
        session.send("three", emptyList(), emptyList())
        val seen = openai.calls.single().second
        assertEquals(listOf("one", "Claude says hi", "two", "Claude says hi", "three"), seen.map { (it.parts.single() as Part.Text).text })
        assertTrue(seen.all { it.native == null }, "another provider gets plain text, not Claude's own records")

        val labels = session.items.value.filterIsInstance<ChatItem.Assistant>().map { it.by }
        assertEquals(listOf("Claude · claude-opus-5-5", "Claude · claude-haiku-5-5", "OpenAI · gpt-test"), labels)
        assertTrue(session.items.value.any { it is ChatItem.Notice && "OpenAI" in it.text })
    }

    @Test
    fun theBridgeKeepsTheSessionForAModelAndSendsHistoryForAnotherAgent() {
        val requests = mutableListOf<BridgeTurnRequest>()
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/api/assistant") { ex ->
            val (code, body) = when {
                ex.requestURI.path == "/api/assistant" ->
                    200 to """{"agents":[{"id":"claude-code","name":"Claude Code","defaultModel":"sonnet","models":[{"id":"opus","name":"Opus"},{"id":"haiku","name":"Haiku"}]},{"id":"codex","name":"Codex"}]}"""
                ex.requestURI.path == "/api/assistant/turn" -> {
                    val req = AppJson.decodeFromString(BridgeTurnRequest.serializer(), ex.requestBody.readBytes().toString(Charsets.UTF_8))
                    requests += req
                    200 to """{"sessionId":"${req.sessionId ?: "s-${req.agent}"}","text":"from ${req.agent}","actions":[],"agent":"${req.agent}","model":${req.model?.let { "\"$it\"" } ?: "null"}}"""
                }
                else -> 404 to "{}"
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            val store = memoryStore()
            store.setMeta(SyncClient.META_URL, "http://127.0.0.1:${http.address.port}")
            store.setMeta(SyncClient.META_TOKEN, "test-token")
            val catalog = AppCatalog(store, testFoods())
            val session = AgentSession(store, catalog, Matching(store, catalog)) { _, _ -> error("no API in this test") }
            session.settings.mode = AgentMode.SERVER
            session.settings.setServerModel("claude-code", "haiku") // this phone's default
            session.clear()

            val agents = session.refreshServerAgents().getOrThrow()
            assertEquals(listOf("opus", "haiku"), agents.first().models.map { it.id })

            session.send("hello", emptyList(), emptyList())
            session.choose(Choice(AgentMode.SERVER, "claude-code", "opus"))
            session.send("again", emptyList(), emptyList())
            session.choose(Choice(AgentMode.SERVER, "codex", null))
            session.send("your turn", emptyList(), emptyList())

            val (first, second, third) = requests
            assertEquals("haiku", first.model)
            assertNull(first.sessionId)
            assertTrue(first.history.isEmpty())
            assertEquals("s-claude-code", second.sessionId, "a model change keeps the session")
            assertEquals("opus", second.model)
            assertTrue(second.history.isEmpty())
            assertNull(third.sessionId, "another agent starts fresh")
            assertEquals("codex", third.agent)
            assertEquals(listOf("user", "assistant", "user", "assistant"), third.history.map { it.role })
            assertEquals("claude-code", third.history[1].agent)

            val labels = session.items.value.filterIsInstance<ChatItem.Assistant>().map { it.by }
            assertEquals(listOf("Claude Code · haiku", "Claude Code · opus", "Codex"), labels)
        } finally {
            http.stop(0)
        }
    }

    /** The phone starts a background turn and checks back; a failed check in between costs nothing. */
    @Test
    fun aServerTurnIsCollectedByCheckingBack() {
        var polls = 0
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/api/assistant") { ex ->
            val (code, body) = when (ex.requestURI.path) {
                "/api/assistant/turns" -> 202 to """{"turnId":"turn-1","status":"running"}"""
                "/api/assistant/turns/turn-1" -> when (++polls) {
                    1 -> 503 to """{"error":"busy"}""" // a dropped or failed check is retried
                    2 -> 200 to """{"turnId":"turn-1","status":"running"}"""
                    else -> 200 to """{"turnId":"turn-1","status":"done","result":{"sessionId":"s1","text":"Filed **40** dishes","actions":[{"summary":"File 40 dishes under Main","tool":"categorize_recipes"}],"agent":"codex","model":null}}"""
                }
                else -> 404 to "{}"
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            val store = memoryStore()
            store.setMeta(SyncClient.META_URL, "http://127.0.0.1:${http.address.port}")
            store.setMeta(SyncClient.META_TOKEN, "test-token")
            val catalog = AppCatalog(store, testFoods())
            val session = AgentSession(store, catalog, Matching(store, catalog)) { _, _ -> error("no API in this test") }
            session.choose(Choice(AgentMode.SERVER, "codex", null))

            session.send("sort my recipes", emptyList(), emptyList())
            assertEquals(3, polls)
            assertEquals("Filed **40** dishes", session.items.value.filterIsInstance<ChatItem.Assistant>().single().text)
            assertEquals("File 40 dishes under Main", session.items.value.filterIsInstance<ChatItem.Action>().single().summary)
            assertEquals("", store.meta(AgentSession.META_PENDING_TURN), "collected, so nothing to resume")

            // A reply the phone stopped waiting for is picked up when the chat opens again.
            polls = 2
            store.setMeta(AgentSession.META_PENDING_TURN, "turn-1|codex|")
            session.clear()
            session.resumePending()
            assertEquals("Filed **40** dishes", session.items.value.filterIsInstance<ChatItem.Assistant>().single().text)
        } finally {
            http.stop(0)
        }
    }
}
