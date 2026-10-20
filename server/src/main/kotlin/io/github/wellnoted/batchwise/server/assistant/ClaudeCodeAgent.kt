package io.github.wellnoted.batchwise.server.assistant

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

/**
 * Claude Code in print mode, under the CLI's own sign-in:
 *
 * `claude -p --input-format stream-json --output-format stream-json --verbose`,
 * plus `--resume <id>` to continue. The message (with images as base64 blocks)
 * goes in on stdin, and the run is parsed from the stream-json events.
 *
 * It's locked down to the BatchWise tools: `--tools=` removes every built-in
 * tool (shell, files, web), `--strict-mcp-config` ignores the user's other MCP
 * servers, and `--permission-mode dontAsk` with `--allowedTools mcp__batchwise`
 * denies anything else without prompting.
 *
 * Arguments avoid quotes, spaces and newlines (the system prompt goes in a
 * file), because Windows passes them through a single command-line string.
 */
class ClaudeCodeAgent(
    /** The program and any leading arguments, from [Launcher.resolve]. */
    private val launcher: List<String>,
    private val timeoutSeconds: Long = 240,
    private val extraArgs: List<String> = emptyList(),
    override val defaultModel: String? = null,
    /** Model ids for the picker; empty offers the CLI's aliases, which always point at the latest of each. */
    private val modelIds: List<String> = emptyList(),
) : AssistantAgent {
    override val id = "claude-code"
    override val displayName = "Claude Code"

    override suspend fun models(): List<AssistantModel> =
        if (modelIds.isEmpty()) ALIASES else modelIds.map { m -> ALIASES.firstOrNull { it.id == m } ?: AssistantModel(m, m) }

    private val json = Json { ignoreUnknownKeys = true }

    fun command(input: TurnInput, mcpConfigPath: String, systemPromptPath: String): List<String> = buildList {
        addAll(launcher); add("-p")
        add("--input-format"); add("stream-json")
        add("--output-format"); add("stream-json"); add("--verbose")
        add("--tools=")
        add("--strict-mcp-config"); add("--mcp-config"); add(mcpConfigPath)
        add("--allowedTools"); add("mcp__batchwise")
        add("--permission-mode"); add("dontAsk")
        add("--append-system-prompt-file"); add(systemPromptPath)
        input.model?.let { add("--model"); add(it) }
        input.sessionId?.let { add("--resume"); add(it) }
        addAll(extraArgs)
    }

    fun mcpConfig(input: TurnInput) = buildJsonObject {
        putJsonObject("mcpServers") {
            putJsonObject("batchwise") {
                put("type", "http")
                put("url", input.mcpUrl)
                putJsonObject("headers") { put("Authorization", "Bearer ${input.mcpToken}") }
            }
        }
    }.toString()

    fun userMessage(input: TurnInput) = buildJsonObject {
        put("type", "user")
        putJsonObject("message") {
            put("role", "user")
            putJsonArray("content") {
                input.images.forEach { img ->
                    addJsonObject {
                        put("type", "image")
                        putJsonObject("source") {
                            put("type", "base64"); put("media_type", img.mimeType)
                            put("data", Base64.getEncoder().encodeToString(img.bytes))
                        }
                    }
                }
                addJsonObject { put("type", "text"); put("text", input.text) }
            }
        }
    }.toString()

    override suspend fun turn(input: TurnInput): TurnOutput {
        val dir = CliProcess.tempDir()
        // The token sits in an owner-only file, not on the command line where `ps` would show it.
        val config = CliProcess.writePrivate(dir.resolve("mcp.json"), mcpConfig(input).toByteArray())
        val prompt = CliProcess.writePrivate(dir.resolve("system-prompt.md"), input.systemPrompt.toByteArray())
        val proc = CliProcess.start(command(input, config.toString(), prompt.toString()), dir)
        proc.use { p ->
            p.send(userMessage(input))
            p.closeInput()

            var sessionId = input.sessionId
            val texts = mutableListOf<String>()
            val pending = linkedMapOf<String, String>() // tool_use id → tool name
            val actions = mutableListOf<AssistantAction>()
            var final: String? = null
            var failed: String? = null

            val timedOut = try {
                withTimeout(timeoutSeconds * 1000) {
                    for (line in p.lines) {
                        val ev = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                        (ev["session_id"] as? JsonPrimitive)?.contentOrNull?.let { sessionId = it }
                        when ((ev["type"] as? JsonPrimitive)?.contentOrNull) {
                            "assistant" -> blocks(ev).forEach { b ->
                                when (b.str("type")) {
                                    "text" -> b.str("text")?.takeIf { it.isNotBlank() }?.let(texts::add)
                                    "tool_use" -> b.str("id")?.let { pending[it] = b.str("name") ?: "tool" }
                                }
                            }
                            "user" -> blocks(ev).filter { it.str("type") == "tool_result" }.forEach { b ->
                                val tool = pending.remove(b.str("tool_use_id")) ?: return@forEach
                                val isError = (b["is_error"] as? JsonPrimitive)?.booleanOrNull == true
                                actions += AssistantService.summarize(tool, resultText(b["content"]), isError)
                            }
                            "result" -> {
                                final = ev.str("result")
                                if ((ev["is_error"] as? JsonPrimitive)?.booleanOrNull == true) failed = final ?: ev.str("subtype") ?: "error"
                            }
                        }
                    }
                }
                false
            } catch (_: TimeoutCancellationException) {
                true
            }

            if (timedOut) {
                val partial = texts.lastOrNull()?.let { "$it\n\n" }.orEmpty()
                return TurnOutput(sessionId ?: throw AssistantException("Claude Code timed out after ${timeoutSeconds}s before starting"),
                    partial + "(Stopped after $timeoutSeconds seconds. Ask me to continue.)", actions)
            }
            val exit = p.waitFor()
            val sid = sessionId
            if (failed != null || sid == null || (final == null && texts.isEmpty())) {
                val reason = failed ?: p.stderrTail().ifEmpty { "exit code $exit" }
                throw AssistantException("Claude Code didn't finish the turn: ${reason.take(500)}")
            }
            return TurnOutput(sid, final ?: texts.last(), actions)
        }
    }

    private fun blocks(ev: JsonObject): List<JsonObject> =
        ((ev["message"] as? JsonObject)?.get("content") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

    private fun resultText(content: kotlinx.serialization.json.JsonElement?): String? = when (content) {
        is JsonPrimitive -> content.contentOrNull
        is JsonArray -> content.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("\n")
        else -> null
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        val ALIASES = listOf(
            AssistantModel("opus", "Opus", "Most capable"),
            AssistantModel("sonnet", "Sonnet", "Fast and capable"),
            AssistantModel("haiku", "Haiku", "Fastest"),
        )
    }
}
