package io.github.wellnoted.batchwise.agent

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.HttpURLConnection
import java.net.URL

// ---- A provider-neutral conversation ----

sealed interface Part {
    data class Text(val text: String) : Part
    /** A JPEG or PNG, base64 without line breaks. */
    data class Image(val base64: String, val mimeType: String = "image/jpeg") : Part
    data class ToolCall(val id: String, val name: String, val input: JsonObject) : Part
    data class ToolResult(val callId: String, val name: String, val content: String, val isError: Boolean) : Part
}

enum class Role { USER, ASSISTANT }

/**
 * One turn. [native] holds the provider's own record of an assistant turn
 * (the Claude SDK's Message, Gemini's raw parts), sent back unchanged on the
 * same provider and model so reasoning blocks and signatures survive.
 */
data class Turn(val role: Role, val parts: List<Part>, val native: Any? = null, val nativeModel: String? = null)

enum class Stop { END, TOOL_USE, MAX_TOKENS, REFUSAL, OTHER }

data class Reply(val turn: Turn, val stop: Stop, val detail: String? = null)

data class ModelInfo(val id: String, val name: String)

class ProviderException(message: String) : Exception(message)

/** A plain message for an HTTP failure from any provider. */
internal fun httpProblem(provider: String, code: Int, body: String): String = when (code) {
    401, 403 -> "$provider didn't accept the API key. Check it in Assistant settings."
    404 -> "$provider doesn't know that model. Pick another in Assistant settings."
    413 -> "That was too large for $provider. Try fewer or smaller photos."
    429 -> "$provider is rate-limiting this key, or it's out of credit. Wait a moment and try again."
    500, 502, 503, 504, 529 -> "$provider is overloaded or having trouble right now. Try again shortly."
    else -> "$provider: HTTP $code ${body.take(200)}"
}

/** A chat model that can call tools. Calls block; run them off the main thread. */
interface ChatProvider {
    val kind: ProviderKind
    fun send(model: String, system: String, history: List<Turn>, tools: List<ToolSpec>): Reply
    fun models(): List<ModelInfo>
}

enum class ProviderKind(val label: String, val needsKey: Boolean, val defaultModel: String) {
    CLAUDE("Claude", true, "claude-opus-5-5"),
    OPENAI("OpenAI", true, ""),
    GEMINI("Gemini", true, ""),
    OLLAMA("Ollama", false, ""),
}

private val wire = Json { ignoreUnknownKeys = true; explicitNulls = false }

// ---- Claude, through the official Anthropic Java SDK ----

class ClaudeProvider(apiKey: String) : ChatProvider {
    override val kind = ProviderKind.CLAUDE
    private val client: AnthropicClient = AnthropicOkHttpClient.builder().apiKey(apiKey).build()

    override fun send(model: String, system: String, history: List<Turn>, tools: List<ToolSpec>): Reply {
        val b = MessageCreateParams.builder().model(model).maxTokens(16000L).system(system)
        tools.forEach { t -> b.addTool(toTool(t)) }
        history.forEach { turn ->
            val native = turn.native as? Message
            if (turn.role == Role.ASSISTANT && native != null && turn.nativeModel == model) {
                // Same model: send the reply back exactly as received (thinking blocks included).
                b.addMessage(native.toParam())
            } else {
                b.addMessage(
                    MessageParam.builder()
                        .role(if (turn.role == Role.USER) MessageParam.Role.USER else MessageParam.Role.ASSISTANT)
                        .contentOfBlockParams(turn.parts.mapNotNull(::toBlock))
                        .build(),
                )
            }
        }
        if (model.startsWith("claude-opus-5") || model == "claude-fable-5-1" || model == "claude-sonnet-5-5") {
            // Server-side fallback when a safety classifier declines: the API retries on a suitable model.
            b.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            b.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        }
        val message = try {
            client.messages().create(b.build())
        } catch (e: com.anthropic.errors.AnthropicServiceException) {
            throw ProviderException(httpProblem("Claude", e.statusCode(), e.message.orEmpty()))
        } catch (e: com.anthropic.errors.AnthropicIoException) {
            throw ProviderException("Couldn't reach Claude: ${e.message}")
        }
        val parts = message.content().mapNotNull { block ->
            block.text().map<Part> { Part.Text(it.text()) }.orElse(null)
                ?: block.toolUse().map<Part> { tu ->
                    val json = tu._input().convert(com.fasterxml.jackson.databind.JsonNode::class.java)?.toString() ?: "{}"
                    Part.ToolCall(tu.id(), tu.name(), wire.parseToJsonElement(json) as? JsonObject ?: JsonObject(emptyMap()))
                }.orElse(null)
        }
        val reason = message.stopReason().orElse(null)
        val stop = when (reason) {
            StopReason.TOOL_USE -> Stop.TOOL_USE
            StopReason.END_TURN, StopReason.STOP_SEQUENCE -> Stop.END
            StopReason.MAX_TOKENS -> Stop.MAX_TOKENS
            StopReason.REFUSAL -> Stop.REFUSAL
            else -> if (parts.any { it is Part.ToolCall }) Stop.TOOL_USE else Stop.OTHER
        }
        val detail = if (stop == Stop.REFUSAL) message.stopDetails().map { it.explanation().orElse(null) }.orElse(null) else null
        return Reply(Turn(Role.ASSISTANT, parts, native = message, nativeModel = model), stop, detail)
    }

    override fun models(): List<ModelInfo> =
        client.models().list().autoPager().map { ModelInfo(it.id(), it.displayName()) }.toList()

    private fun toTool(t: ToolSpec): Tool {
        val props = Tool.InputSchema.Properties.builder()
        (t.schema["properties"] as? JsonObject)?.forEach { (k, v) -> props.putAdditionalProperty(k, JsonValue.from(plain(v))) }
        val schema = Tool.InputSchema.builder().properties(props.build())
        (t.schema["required"] as? JsonArray)?.let { r -> schema.required(r.map { it.jsonPrimitive.content }) }
        return Tool.builder().name(t.name).description(t.description).inputSchema(schema.build()).build()
    }

    private fun toBlock(p: Part): ContentBlockParam? = when (p) {
        is Part.Text -> ContentBlockParam.ofText(TextBlockParam.builder().text(p.text).build())
        is Part.Image -> ContentBlockParam.ofImage(
            ImageBlockParam.builder().source(
                Base64ImageSource.builder().data(p.base64)
                    .mediaType(if (p.mimeType == "image/png") Base64ImageSource.MediaType.IMAGE_PNG else Base64ImageSource.MediaType.IMAGE_JPEG)
                    .build(),
            ).build(),
        )
        is Part.ToolCall -> ContentBlockParam.ofToolUse(
            com.anthropic.models.messages.ToolUseBlockParam.builder().id(p.id).name(p.name).input(JsonValue.from(plain(p.input))).build(),
        )
        is Part.ToolResult -> ContentBlockParam.ofToolResult(
            ToolResultBlockParam.builder().toolUseId(p.callId).content(p.content).isError(p.isError).build(),
        )
    }
}

/** kotlinx JSON to plain Kotlin values, for the SDK's JsonValue. */
internal fun plain(e: JsonElement): Any? = when (e) {
    is JsonNull -> null
    is JsonObject -> e.mapValues { plain(it.value) }
    is JsonArray -> e.map { plain(it) }
    is JsonPrimitive -> if (e.isString) e.content else e.booleanOrNull ?: e.longOrNull ?: e.doubleOrNull ?: e.content
}

// ---- HTTP helper for the other providers ----

private fun http(method: String, url: String, headers: Map<String, String>, body: String?, provider: String = URL(url).host): String {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.requestMethod = method
        c.connectTimeout = 20_000
        c.readTimeout = 180_000
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        if (code !in 200..299) throw ProviderException(httpProblem(provider, code, text))
        return text
    } catch (e: java.io.IOException) {
        throw ProviderException("Couldn't reach $provider (${URL(url).host}): ${e.message}")
    } finally {
        c.disconnect()
    }
}

// ---- OpenAI, and Ollama through its OpenAI-compatible /v1 API ----

class OpenAiCompatibleProvider(
    override val kind: ProviderKind,
    private val baseUrl: String,
    private val apiKey: String?,
) : ChatProvider {
    private fun headers() = if (apiKey.isNullOrBlank()) emptyMap() else mapOf("Authorization" to "Bearer $apiKey")

    override fun send(model: String, system: String, history: List<Turn>, tools: List<ToolSpec>): Reply {
        val body = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", system) }
                history.forEach { turn ->
                    if (turn.role == Role.USER) {
                        val results = turn.parts.filterIsInstance<Part.ToolResult>()
                        results.forEach { r -> addJsonObject { put("role", "tool"); put("tool_call_id", r.callId); put("content", r.content) } }
                        val rest = turn.parts.filter { it !is Part.ToolResult }
                        if (rest.isNotEmpty()) addJsonObject {
                            put("role", "user")
                            putJsonArray("content") {
                                rest.forEach { p ->
                                    when (p) {
                                        is Part.Text -> addJsonObject { put("type", "text"); put("text", p.text) }
                                        is Part.Image -> addJsonObject { put("type", "image_url"); putJsonObject("image_url") { put("url", "data:${p.mimeType};base64,${p.base64}") } }
                                        else -> Unit
                                    }
                                }
                            }
                        }
                    } else addJsonObject {
                        put("role", "assistant")
                        put("content", turn.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text })
                        val calls = turn.parts.filterIsInstance<Part.ToolCall>()
                        if (calls.isNotEmpty()) putJsonArray("tool_calls") {
                            calls.forEach { tc ->
                                addJsonObject {
                                    put("id", tc.id); put("type", "function")
                                    putJsonObject("function") { put("name", tc.name); put("arguments", tc.input.toString()) }
                                }
                            }
                        }
                    }
                }
            }
            putJsonArray("tools") {
                tools.forEach { t ->
                    addJsonObject {
                        put("type", "function")
                        putJsonObject("function") { put("name", t.name); put("description", t.description); put("parameters", t.schema) }
                    }
                }
            }
        }
        val res = wire.parseToJsonElement(http("POST", "$baseUrl/chat/completions", headers(), body.toString(), kind.label)).jsonObject
        val choice = res["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: throw ProviderException("${kind.label} returned no answer")
        val msg = choice["message"]?.jsonObject ?: JsonObject(emptyMap())
        val parts = mutableListOf<Part>()
        (msg["content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { parts += Part.Text(it) }
        (msg["tool_calls"] as? JsonArray)?.forEachIndexed { i, el ->
            val o = el.jsonObject
            val fn = o["function"]?.jsonObject ?: return@forEachIndexed
            val args = fn["arguments"]?.let { a -> if (a is JsonObject) a else (a as? JsonPrimitive)?.contentOrNull?.let { runCatching { wire.parseToJsonElement(it).jsonObject }.getOrNull() } }
            parts += Part.ToolCall(o["id"]?.jsonPrimitive?.contentOrNull ?: "call_$i", fn["name"]!!.jsonPrimitive.content, args ?: JsonObject(emptyMap()))
        }
        val stop = when (choice["finish_reason"]?.jsonPrimitive?.contentOrNull) {
            "tool_calls" -> Stop.TOOL_USE
            "stop" -> if (parts.any { it is Part.ToolCall }) Stop.TOOL_USE else Stop.END
            "length" -> Stop.MAX_TOKENS
            "content_filter" -> Stop.REFUSAL
            else -> if (parts.any { it is Part.ToolCall }) Stop.TOOL_USE else Stop.END
        }
        return Reply(Turn(Role.ASSISTANT, parts), stop)
    }

    override fun models(): List<ModelInfo> {
        val res = wire.parseToJsonElement(http("GET", "$baseUrl/models", headers(), null, kind.label)).jsonObject
        return res["data"]?.jsonArray?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }?.sorted()?.map { ModelInfo(it, it) }.orEmpty()
    }
}

// ---- Gemini ----

class GeminiProvider(private val apiKey: String) : ChatProvider {
    override val kind = ProviderKind.GEMINI
    private val base = "https://generativelanguage.googleapis.com/v1beta"

    override fun send(model: String, system: String, history: List<Turn>, tools: List<ToolSpec>): Reply {
        val body = buildJsonObject {
            putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", system) } } }
            putJsonArray("contents") {
                history.forEach { turn ->
                    val native = turn.native as? JsonArray
                    addJsonObject {
                        put("role", if (turn.role == Role.USER) "user" else "model")
                        if (turn.role == Role.ASSISTANT && native != null && turn.nativeModel == model) {
                            // Gemini's own parts, sent back as received (keeps thought signatures).
                            put("parts", native)
                        } else putJsonArray("parts") {
                            turn.parts.forEach { p ->
                                when (p) {
                                    is Part.Text -> addJsonObject { put("text", p.text) }
                                    is Part.Image -> addJsonObject { putJsonObject("inlineData") { put("mimeType", p.mimeType); put("data", p.base64) } }
                                    is Part.ToolCall -> addJsonObject { putJsonObject("functionCall") { put("name", p.name); put("args", p.input) } }
                                    is Part.ToolResult -> addJsonObject {
                                        putJsonObject("functionResponse") {
                                            put("name", p.name)
                                            putJsonObject("response") { put(if (p.isError) "error" else "result", runCatching { wire.parseToJsonElement(p.content) }.getOrElse { JsonPrimitive(p.content) }) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            putJsonArray("tools") {
                addJsonObject {
                    putJsonArray("functionDeclarations") {
                        tools.forEach { t -> addJsonObject { put("name", t.name); put("description", t.description); put("parameters", t.schema) } }
                    }
                }
            }
        }
        val res = wire.parseToJsonElement(
            http("POST", "$base/models/${model.removePrefix("models/")}:generateContent", mapOf("x-goog-api-key" to apiKey), body.toString(), "Gemini"),
        ).jsonObject
        val candidate = res["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw ProviderException("Gemini returned no answer" + (res["promptFeedback"]?.let { ": $it" } ?: ""))
        val rawParts = candidate["content"]?.jsonObject?.get("parts") as? JsonArray ?: buildJsonArray { }
        val parts = rawParts.mapIndexedNotNull { i, el ->
            val o = el.jsonObject
            when {
                o["functionCall"] != null -> o["functionCall"]!!.jsonObject.let { fc ->
                    Part.ToolCall(fc["id"]?.jsonPrimitive?.contentOrNull ?: "gemini_$i", fc["name"]!!.jsonPrimitive.content, fc["args"] as? JsonObject ?: JsonObject(emptyMap()))
                }
                o["text"] != null && o["thought"]?.jsonPrimitive?.booleanOrNull != true -> Part.Text(o["text"]!!.jsonPrimitive.content)
                else -> null
            }
        }
        val stop = when {
            parts.any { it is Part.ToolCall } -> Stop.TOOL_USE
            else -> when (candidate["finishReason"]?.jsonPrimitive?.contentOrNull) {
                "MAX_TOKENS" -> Stop.MAX_TOKENS
                "SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION" -> Stop.REFUSAL
                else -> Stop.END
            }
        }
        return Reply(Turn(Role.ASSISTANT, parts, native = rawParts, nativeModel = model), stop)
    }

    override fun models(): List<ModelInfo> {
        val res = wire.parseToJsonElement(http("GET", "$base/models?pageSize=200", mapOf("x-goog-api-key" to apiKey), null, "Gemini")).jsonObject
        return res["models"]?.jsonArray?.mapNotNull { el ->
            val o = el.jsonObject
            val methods = o["supportedGenerationMethods"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            if ("generateContent" !in methods) return@mapNotNull null
            val id = o["name"]!!.jsonPrimitive.content.removePrefix("models/")
            ModelInfo(id, o["displayName"]?.jsonPrimitive?.contentOrNull ?: id)
        }.orEmpty()
    }
}
