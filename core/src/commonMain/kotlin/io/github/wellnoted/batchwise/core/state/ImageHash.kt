package io.github.wellnoted.batchwise.core.state

/** Photos are addressed by the SHA-256 of their bytes, written as 64 lowercase hex characters. */
object ImageHash {
    private val FORM = Regex("[0-9a-f]{64}")

    fun isValid(s: String) = FORM.matches(s)
}
