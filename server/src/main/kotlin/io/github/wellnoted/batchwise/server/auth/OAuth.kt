package io.github.wellnoted.batchwise.server.auth

import io.github.wellnoted.batchwise.core.state.Domain
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * A client registered through `POST /register` (RFC 7591), such as the Gemini app or a
 * claude.ai connector. Only the hash of its secret is kept, if it asked for one.
 */
@Serializable
data class OAuthClient(
    val id: String,
    val name: String,
    val redirectUris: List<String>,
    /** none, client_secret_post or client_secret_basic. */
    val authMethod: String,
    val secretHash: String? = null,
    val createdAt: String,
)

/** A short code from `oauth code` that the owner types on the approval page. Stored hashed, works once. */
@Serializable
data class ApprovalCode(
    val id: String,
    val hash: String,
    val createdAt: String,
    val expiresAt: String,
    val usedAt: String? = null,
)

/** An authorization code, handed to the client's redirect URI and exchanged once at `/token`. */
@Serializable
data class AuthCode(
    val hash: String,
    val clientId: String,
    val redirectUri: String,
    val codeChallenge: String,
    val resource: String,
    val scopes: Map<Domain, Access>,
    val expiresAt: String,
    val usedAt: String? = null,
    /** The grant this code produced, so a replayed code can revoke it. */
    val grantId: String? = null,
)

/**
 * One linked app: its refresh token and the BatchWise token it currently holds.
 * Removing the grant, or the token through `token revoke`, unlinks it.
 */
@Serializable
data class OAuthGrant(
    val id: String,
    val clientId: String,
    val refreshHash: String,
    /** The refresh token before the last rotation. Presenting it again means it leaked, so the grant is revoked. */
    val previousRefreshHash: String? = null,
    val refreshExpiresAt: String,
    val tokenId: String,
    val resource: String,
    val scopes: Map<Domain, Access>,
    /** Google asks for persistent linking: its refresh token stays the same and its expiry is extended. */
    val rotate: Boolean,
    val createdAt: String,
)

/** Everything OAuth keeps, in `oauth.json` next to `tokens.json`. */
@Serializable
data class OAuthState(
    val clients: List<OAuthClient> = emptyList(),
    val approvalCodes: List<ApprovalCode> = emptyList(),
    val authCodes: List<AuthCode> = emptyList(),
    val grants: List<OAuthGrant> = emptyList(),
)

object OAuthRules {
    private val random = SecureRandom()

    // Google's account-linking redirects, Gemini's per-account form among them:
    // https://oauth-redirect.googleusercontent.com/r/user_bound_custom-mcp-<id>-<host>
    private val google = Regex("""^https://oauth-redirect(-sandbox|-test)?\.googleusercontent\.com/[ra]/[A-Za-z0-9._~-]+(/[A-Za-z0-9._~-]+)*$""")
    private const val CLAUDE = "https://claude.ai/api/mcp/auth_callback"
    private val loopback = Regex("""^http://(127\.0\.0\.1|localhost)(:[0-9]{1,5})?(/[A-Za-z0-9._~/-]*)?$""")

    /** True for the redirect URIs `/register` accepts. Matched on the raw string, nothing is normalised. */
    fun allowedRedirect(uri: String): Boolean =
        !uri.contains("..") && (google.matches(uri) || uri == CLAUDE || loopback.matches(uri))

    fun isGoogle(uri: String) = google.matches(uri)

    val AUTH_METHODS = setOf("none", "client_secret_post", "client_secret_basic")
    val GRANT_TYPES = setOf("authorization_code", "refresh_token")

    fun secret(prefix: String): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    // No 0/O, 1/I/L: the code is read off a terminal and typed on a phone.
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    /** An approval code like `K7QD-9XMP`: 8 characters from 31, about 40 bits, with a throttle and a 10-minute life. */
    fun approvalCode(): String {
        val chars = (1..8).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        return chars.take(4) + "-" + chars.drop(4)
    }

    /** How a typed approval code is compared: case, spaces and dashes don't matter. */
    fun normaliseApprovalCode(code: String) = code.uppercase().filter { it.isLetterOrDigit() }

    /** PKCE S256: base64url(SHA-256(verifier)) without padding. */
    fun s256(verifier: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private val verifierChars = Regex("^[A-Za-z0-9._~-]{43,128}$")
    fun validVerifier(v: String) = verifierChars.matches(v)
}
