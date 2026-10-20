package io.github.wellnoted.batchwise.server.assistant

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Codex through `codex app-server` (JSON-RPC over stdio), under the CLI's own
 * sign-in: `initialize`, then `thread/start` or `thread/resume`, then
 * `turn/start`, reading `item/completed` and `turn/completed` notifications.
 *
 * The BatchWise tools come from the server's MCP endpoint, configured on the
 * command line with the token passed in an environment variable. That gives
 * Codex exactly the tools Claude Code gets, and it survives `thread/resume`.
 * The thread runs read-only with approvals off. Any approval request is
 * declined, so Codex can't run commands or edit files.
 */
class CodexAgent(
    /** The program and any leading arguments, from [Launcher.resolve]. */
    private val launcher: List<String>,
    private val timeoutSeconds: Long = 240,
    private val extraArgs: List<String> = emptyList(),
    override val defaultModel: String? = null,
) : AssistantAgent {
    override val id = "codex"
    override val displayName = "Codex"

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile private var modelCache: Pair<Long, List<AssistantModel>>? = null
    private val modelLock = Mutex()

    /** The models the signed-in account can use, from Codex itself (`model/list`), cached for an hour. Empty if it can't say. */
    override suspend fun models(): List<AssistantModel> = modelLock.withLock {
        modelCache?.takeIf { System.currentTimeMillis() - it.first < 3_600_000 }?.let { return@withLock it.second }
        val fetched = runCatching { fetchModels() }.getOrDefault(emptyList())
        if (fetched.isNotEmpty()) modelCache = System.currentTimeMillis() to fetched
        fetched
    }

    private suspend fun fetchModels(): List<AssistantModel> {
        val proc = CliProcess.start(launcher + "app-server" + extraArgs, CliProcess.tempDir())
        return proc.use { p ->
            withTimeout(20_000) {
                p.send(buildJsonObject { put("jsonrpc", "2.0"); put("id", 1); put("method", "initialize"); putJsonObject("params") { putJsonObject("clientInfo") { put("name", "batchwise"); put("version", "0.1") } } }.toString())
                awaitResponse(p, 1)
                p.send("""{"jsonrpc":"2.0","method":"initialized"}""")
                val models = mutableListOf<AssistantModel>()
                var cursor: String? = null
                var id = 2
                do {
                    p.send(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("method", "model/list"); putJsonObject("params") { cursor?.let { put("cursor", it) } } }.toString())
                    val page = awaitResponse(p, id++)
                    (page["data"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                        .filter { (it["hidden"] as? JsonPrimitive)?.contentOrNull != "true" }
                        .forEach { m ->
                            val slug = m.str("model") ?: m.str("id") ?: return@forEach
                            val images = (m["inputModalities"] as? JsonArray)?.let { a -> a.any { (it as? JsonPrimitive)?.contentOrNull == "image" } } ?: true
                            models += AssistantModel(slug, m.str("displayName") ?: slug, m.str("description"), images)
                        }
                    cursor = page.str("nextCursor")
                } while (cursor != null && id < 7)
                models
            }
        }
    }

    // Values without TOML quotes: Codex reads them as strings anyway, and Windows would strip the quotes.
    fun command(input: TurnInput): List<String> = buildList {
        addAll(launcher); add("app-server")
        add("-c"); add("mcp_servers.batchwise.url=${input.mcpUrl}")
        add("-c"); add("mcp_servers.batchwise.bearer_token_env_var=$TOKEN_ENV")
        add("-c"); add("mcp_servers.batchwise.default_tools_approval_mode=approve")
        addAll(extraArgs)
    }

    override suspend fun turn(input: TurnInput): TurnOutput {
        val dir = CliProcess.tempDir()
        val imagePaths = input.images.mapIndexed { i, img ->
            CliProcess.writePrivate(dir.resolve("image-${i + 1}.${img.extension}"), img.bytes).toString()
        }
        val proc = CliProcess.start(command(input), dir, env = mapOf(TOKEN_ENV to input.mcpToken))
        proc.use { p ->
            var nextId = 1
            fun request(method: String, params: JsonObject): Int {
                val id = nextId++
                p.send(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params) }.toString())
                return id
            }

            var threadId = input.sessionId
            val texts = mutableListOf<String>()
            val actions = mutableListOf<AssistantAction>()
            var turnError: String? = null

            val timedOut = try {
                withTimeout(timeoutSeconds * 1000) {
                    val init = request("initialize", buildJsonObject {
                        putJsonObject("clientInfo") { put("name", "batchwise"); put("version", "0.1") }
                    })
                    awaitResponse(p, init)
                    p.send("""{"jsonrpc":"2.0","method":"initialized"}""")

                    val threadParams = buildJsonObject {
                        put("cwd", dir.toString())
                        put("sandbox", "read-only")
                        put("approvalPolicy", "never")
                        put("developerInstructions", input.systemPrompt)
                        input.model?.let { put("model", it) }
                        threadId?.let { put("threadId", it) }
                    }
                    val t = request(if (threadId == null) "thread/start" else "thread/resume", threadParams)
                    val started = awaitResponse(p, t)
                    threadId = ((started["thread"] as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull ?: threadId
                        ?: throw AssistantException("Codex didn't return a thread id")

                    request("turn/start", buildJsonObject {
                        put("threadId", threadId)
                        input.model?.let { put("model", it) }
                        putJsonArray("input") {
                            addJsonObject { put("type", "text"); put("text", input.text) }
                            imagePaths.forEach { path -> addJsonObject { put("type", "localImage"); put("path", path) } }
                        }
                    })

                    // Read notifications until the turn completes.
                    while (true) {
                        val msg = next(p) ?: break
                        val method = msg.str("method")
                        val params = msg["params"] as? JsonObject
                        when {
                            // A server request (e.g. an approval): decline it, so nothing outside the BatchWise tools runs.
                            method != null && msg["id"] != null -> p.send(buildJsonObject {
                                put("jsonrpc", "2.0"); put("id", msg["id"]!!)
                                putJsonObject("error") { put("code", -32601); put("message", "not available in the BatchWise assistant") }
                            }.toString())
                            method == "item/completed" -> (params?.get("item") as? JsonObject)?.let { item ->
                                when (item.str("type")) {
                                    "agentMessage" -> item.str("text")?.takeIf { it.isNotBlank() }?.let(texts::add)
                                    "mcpToolCall" -> {
                                        val failed = item.str("status") == "failed" || item["error"].let { it != null && it !is kotlinx.serialization.json.JsonNull }
                                        val text = resultText(item["result"]) ?: (item["error"] as? JsonObject)?.str("message")
                                        actions += AssistantService.summarize(item.str("tool") ?: "tool", text, failed)
                                    }
                                }
                            }
                            method == "error" -> turnError = (params?.get("error") as? JsonObject)?.str("message") ?: params?.str("message") ?: "error"
                            method == "turn/completed" -> {
                                val turn = params?.get("turn") as? JsonObject
                                if (turn?.str("status") == "failed") {
                                    turnError = (turn["error"] as? JsonObject)?.str("message") ?: turnError ?: "the turn failed"
                                }
                                break
                            }
                        }
                    }
                }
                false
            } catch (_: TimeoutCancellationException) {
                true
            }

            val sid = threadId
            if (timedOut) {
                if (sid == null) throw AssistantException("Codex timed out after ${timeoutSeconds}s before starting")
                return TurnOutput(sid, (texts.lastOrNull()?.let { "$it\n\n" }.orEmpty()) + "(Stopped after $timeoutSeconds seconds. Ask me to continue.)", actions)
            }
            if (turnError != null && texts.isEmpty()) throw AssistantException("Codex didn't finish the turn: ${turnError!!.take(500)}")
            if (sid == null || texts.isEmpty()) throw AssistantException("Codex didn't reply: ${p.stderrTail().ifEmpty { "no output" }.take(500)}")
            return TurnOutput(sid, texts.last(), actions)
        }
    }

    /** Waits for the response to request [id], answering nothing else along the way. */
    private suspend fun awaitResponse(p: CliProcess, id: Int): JsonObject {
        while (true) {
            val msg = next(p) ?: run {
                p.waitFor()
                throw AssistantException("Codex exited early: ${p.stderrTail().ifEmpty { "no output" }.take(500)}")
            }
            if ((msg["id"] as? JsonPrimitive)?.contentOrNull == id.toString() && msg["method"] == null) {
                (msg["error"] as? JsonObject)?.let { throw AssistantException("Codex: ${it.str("message") ?: "request failed"}") }
                return msg["result"] as? JsonObject ?: JsonObject(emptyMap())
            }
        }
    }

    private suspend fun next(p: CliProcess): JsonObject? {
        while (true) {
            val line = try { p.lines.receive() } catch (_: ClosedReceiveChannelException) { return null }
            runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull()?.let { return it }
        }
    }

    private fun resultText(result: JsonElement?): String? = when (result) {
        is JsonObject -> (result["content"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("text") }?.joinToString("\n")
        is JsonPrimitive -> result.contentOrNull
        else -> null
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        const val TOKEN_ENV = "BATCHWISE_ASSISTANT_TOKEN"
    }
}
