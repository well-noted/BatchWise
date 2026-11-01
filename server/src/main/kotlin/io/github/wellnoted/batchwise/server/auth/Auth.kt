package io.github.wellnoted.batchwise.server.auth

import io.github.wellnoted.batchwise.core.state.Domain
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Ordered: each level includes the ones below it. */
@Serializable
enum class Access {
    NONE, READ,

    /** Writes become proposals that a person approves in the app. */
    PROPOSE,

    /** Writes apply immediately. They're still audited and undoable. */
    DIRECT,
    ;

    fun atLeast(other: Access) = ordinal >= other.ordinal
}

@Serializable
data class TokenRecord(
    val id: String,
    val name: String,
    /** SHA-256 of the token. The token itself is shown once at creation and never stored. */
    val hash: String,
    val scopes: Map<Domain, Access>,
    /** Device tokens for the household's own phones. They can approve proposals and manage the library. */
    val admin: Boolean = false,
    val createdAt: String,
    /** For a phone paired from a household invite: whose phone it is. */
    val personId: String? = null,
    /** Set for tokens issued through OAuth. Null means the token never expires. */
    val expiresAt: String? = null,
    /** The resource an OAuth token was issued for (`<base>/mcp`). Such a token only works on `/mcp`. */
    val resource: String? = null,
    /** A signed-in browser (the web app). Its changes are recorded as made on that device, like a phone's. */
    val browser: Boolean = false,
) {
    fun expired(now: java.time.Instant) = expiresAt?.let { !java.time.Instant.parse(it).isAfter(now) } ?: false
}

/** Who is making a request. */
data class Principal(
    val id: String,
    val name: String,
    val scopes: Map<Domain, Access>,
    val admin: Boolean,
    /** Set for a household device that writes through the API (a browser): its changes are audited as that device's, not an assistant's. */
    val deviceId: String? = null,
) {
    fun access(d: Domain): Access = scopes[d] ?: Access.NONE
    fun can(d: Domain, a: Access) = access(d).atLeast(a)

    companion object {
        fun admin(id: String, name: String) = Principal(id, name, Domain.entries.associateWith { Access.DIRECT }, admin = true)
    }
}

object Tokens {
    private val random = SecureRandom()

    fun generate(): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return "bw_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun hash(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Constant-time comparison, so response timing doesn't leak how much of a hash matched. */
    fun matches(token: String, hash: String) = MessageDigest.isEqual(hash(token).toByteArray(), hash.toByteArray())

    /**
     * Parses scope specs such as `recipes=direct,plan=propose`. `all=<access>`
     * sets every domain, and specific entries override it.
     */
    fun parseScopes(specs: List<String>): Map<Domain, Access> {
        val pairs = specs.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.map { spec ->
            val parts = spec.split('=', limit = 2)
            require(parts.size == 2) { "scope '$spec' must look like domain=access" }
            parts[0].trim().uppercase() to Access.valueOf(parts[1].trim().uppercase())
        }
        val result = mutableMapOf<Domain, Access>()
        pairs.filter { it.first == "ALL" }.forEach { (_, a) -> Domain.entries.forEach { result[it] = a } }
        pairs.filter { it.first != "ALL" }.forEach { (d, a) -> result[Domain.valueOf(d)] = a }
        return result
    }

    val DEFAULT_AGENT_SCOPES: Map<Domain, Access> = Domain.entries.associateWith { Access.PROPOSE }
}
