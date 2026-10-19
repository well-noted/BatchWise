package io.github.wellnoted.batchwise.core.importing

/**
 * Streams the elements of a top-level JSON array of objects without loading
 * the whole document. Feed it chunks of any size and it returns each object's
 * text as soon as the object is complete.
 *
 * It tolerates truncation. A cut-off file still yields every complete object,
 * and [finish] reports whether a partial one was dropped. Brace matching
 * respects strings and escapes. It only finds the boundaries; the objects are
 * parsed elsewhere.
 */
class JsonObjectScanner {
    private val current = StringBuilder()
    private var started = false // seen the opening '['
    private var depth = 0
    private var inString = false
    private var escaped = false
    private var ended = false

    fun feed(chunk: CharSequence): List<String> {
        val out = mutableListOf<String>()
        for (c in chunk) {
            if (ended) break
            if (!started) {
                if (c == '[') started = true
                else require(c.isWhitespace() || c == '﻿') { "expected a JSON array" }
                continue
            }
            if (depth == 0) {
                when {
                    c == '{' -> { depth = 1; current.append(c) }
                    c == ']' -> ended = true
                    c == ',' || c.isWhitespace() -> Unit
                    else -> throw IllegalArgumentException("expected an object in the array, got '$c'")
                }
                continue
            }
            current.append(c)
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth == 0) {
                        out += current.toString()
                        current.clear()
                    }
                }
            }
        }
        return out
    }

    /** Call when input ends. True means the input was cut off mid-object or before the closing ']'. */
    fun finish(): Truncation = Truncation(
        partialObjectChars = current.length,
        missingArrayEnd = started && !ended,
    )

    data class Truncation(val partialObjectChars: Int, val missingArrayEnd: Boolean) {
        val truncated: Boolean get() = partialObjectChars > 0 || missingArrayEnd
    }
}
