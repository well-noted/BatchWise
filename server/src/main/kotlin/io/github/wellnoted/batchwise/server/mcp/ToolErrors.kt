package io.github.wellnoted.batchwise.server.mcp

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Turns a tool failure into the text a client reads, and a one-line description of the call for the log. */
internal object ToolErrors {
    const val RESTART_HINT = "the server's files changed while it was running; restart the server"

    /**
     * "Error: Type: message", plus "(caused by Type: message)" when the root cause differs and the restart hint for
     * linkage failures. Bad-argument failures keep their own text: it already says what to fix.
     */
    fun text(e: Throwable, validation: Boolean = false): String {
        if (validation) return "Error: ${e.message ?: describe(e)}"
        val sb = StringBuilder("Error: ").append(describe(e))
        val root = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(20).last()
        if (root !== e) {
            val cause = describe(root)
            if (cause != describe(e)) sb.append(" (caused by ").append(cause).append(')')
        }
        if (e is LinkageError || root is LinkageError) sb.append(" - ").append(RESTART_HINT)
        return sb.toString()
    }

    /** "Type: message", the type alone when there is no message, and no second prefix when the message already starts with the type. */
    private fun describe(e: Throwable): String {
        val type = e::class.simpleName ?: e.javaClass.name
        val m = e.message?.takeIf { it.isNotBlank() } ?: return type
        return if (m.startsWith("$type:") || m.startsWith("${e.javaClass.name}:")) m else "$type: $m"
    }

    private val SECRET = Regex("token|key|secret|password|auth|credential|cookie", RegexOption.IGNORE_CASE)

    /** The argument names with short values, secrets hidden. */
    fun argSummary(args: JsonObject): String =
        args.entries.joinToString(", ") { (k, v) -> "$k=" + if (SECRET.containsMatchIn(k)) "<hidden>" else brief(v) }.take(400)

    private fun brief(v: JsonElement): String {
        val s = when (v) {
            is JsonNull -> "null"
            is JsonPrimitive -> v.content
            else -> v.toString()
        }
        return if (s.length > 40) s.take(40) + "..." else s
    }
}
