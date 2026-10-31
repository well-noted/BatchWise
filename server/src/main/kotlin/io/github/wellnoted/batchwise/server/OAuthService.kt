package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.server.auth.Access
import io.github.wellnoted.batchwise.server.auth.ApprovalCode
import io.github.wellnoted.batchwise.server.auth.AuthCode
import io.github.wellnoted.batchwise.server.auth.OAuthClient
import io.github.wellnoted.batchwise.server.auth.OAuthGrant
import io.github.wellnoted.batchwise.server.auth.OAuthRules
import io.github.wellnoted.batchwise.server.auth.OAuthState
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** An OAuth error as RFC 6749 spells it, e.g. `invalid_grant`, answered as JSON with [status]. */
class OAuthException(val error: String, description: String, val status: Int = 400) : RuntimeException(description)

/** The body of `POST /register` (RFC 7591). Google doesn't document what Gemini sends, so everything is optional. */
@Serializable
data class ClientRegistration(
    @SerialName("redirect_uris") val redirectUris: List<String> = emptyList(),
    @SerialName("client_name") val clientName: String? = null,
    @SerialName("grant_types") val grantTypes: List<String>? = null,
    @SerialName("response_types") val responseTypes: List<String>? = null,
    @SerialName("token_endpoint_auth_method") val authMethod: String? = null,
)

@Serializable
data class RegisteredClient(
    @SerialName("client_id") val clientId: String,
    @SerialName("client_id_issued_at") val issuedAt: Long,
    @SerialName("client_secret") val clientSecret: String? = null,
    @SerialName("client_secret_expires_at") val secretExpiresAt: Long? = null,
    @SerialName("client_name") val clientName: String,
    @SerialName("redirect_uris") val redirectUris: List<String>,
    @SerialName("grant_types") val grantTypes: List<String>,
    @SerialName("response_types") val responseTypes: List<String>,
    @SerialName("token_endpoint_auth_method") val authMethod: String,
)

@Serializable
data class OAuthTokens(
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("expires_in") val expiresIn: Long,
    @SerialName("refresh_token") val refreshToken: String,
)

/** A checked `/authorize` request: the client is known and the redirect URI is one it registered. */
data class AuthorizeRequest(
    val client: OAuthClient,
    val redirectUri: String,
    val state: String?,
    val codeChallenge: String,
    val resource: String,
)

/** What `oauth clients` lists. */
data class ClientSummary(val client: OAuthClient, val linked: Int, val tokenIds: List<String>)

/** A sliding-window limit on attempts, like the pairing-code throttle. */
class Throttle(private val max: Int, private val window: Duration, private val clock: Clock) {
    private val hits = ArrayDeque<Instant>()

    fun check(message: String) = synchronized(hits) {
        val now = clock.instant()
        while (hits.isNotEmpty() && hits.first().isBefore(now.minus(window))) hits.removeFirst()
        if (hits.size >= max) throw TooManyAttemptsException(message)
    }

    fun record() = synchronized(hits) { hits.addLast(clock.instant()) }
}

/**
 * OAuth 2.1 sign-in for remote MCP clients (the Gemini app, claude.ai connectors).
 * It ends in an ordinary BatchWise token, so `TokenAuth`, the audit log and
 * `token list`/`token revoke` treat a linked app like any other agent.
 */
class OAuthService(private val store: FileStore, private val clock: Clock = Clock.systemUTC()) {
    // Wrong approval codes, shared by every client, like wrong pairing codes.
    private val approvalFailures = Throttle(10, Duration.ofMinutes(1), clock)
    private val registrations = Throttle(10, Duration.ofHours(1), clock)

    // ---- Registration ----

    suspend fun register(req: ClientRegistration): RegisteredClient {
        registrations.check("too many client registrations; try again later")
        if (req.redirectUris.isEmpty()) throw OAuthException("invalid_redirect_uri", "redirect_uris is required")
        req.redirectUris.firstOrNull { !OAuthRules.allowedRedirect(it) }?.let {
            throw OAuthException("invalid_redirect_uri", "this server doesn't accept the redirect URI ${it.take(200)}")
        }
        val grants = req.grantTypes ?: listOf("authorization_code", "refresh_token")
        (grants - OAuthRules.GRANT_TYPES).takeIf { it.isNotEmpty() }?.let {
            throw OAuthException("invalid_client_metadata", "only authorization_code and refresh_token grants are supported, not ${it.joinToString()}")
        }
        val responses = req.responseTypes ?: listOf("code")
        if (responses.any { it != "code" }) throw OAuthException("invalid_client_metadata", "only the code response type is supported")
        // RFC 7591 defaults to client_secret_basic, but a client that leaves it out most likely expects no secret. PKCE guards the code either way.
        val method = req.authMethod ?: "none"
        if (method !in OAuthRules.AUTH_METHODS) throw OAuthException("invalid_client_metadata", "token_endpoint_auth_method must be none, client_secret_post or client_secret_basic")
        val name = req.clientName?.filter { !it.isISOControl() }?.trim()?.take(60)?.ifEmpty { null } ?: "OAuth client"
        val secret = if (method == "none") null else OAuthRules.secret("bwcs_")
        val now = clock.instant()
        val client = OAuthClient(
            "bwc_" + UUID.randomUUID().toString().replace("-", "").take(20), name, req.redirectUris, method,
            secret?.let(Tokens::hash), now.toString(),
        )
        registrations.record()
        store.commitOAuth { tokens, state ->
            val kept = pruneClients(state, now)
            if (kept.clients.size >= MAX_CLIENTS) throw OAuthException("invalid_client_metadata", "too many registered clients; remove some with `oauth revoke`")
            Triple(tokens, kept.copy(clients = kept.clients + client), Unit)
        }
        return RegisteredClient(
            client.id, now.epochSecond, secret, if (secret != null) 0 else null, name, client.redirectUris,
            grants.distinct(), listOf("code"), method,
        )
    }

    // ---- Approval codes (from the CLI) ----

    /** A code the owner types on the approval page. Only its hash is stored. */
    suspend fun createApprovalCode(ttl: Duration = Duration.ofMinutes(10)): Pair<String, Instant> {
        val code = OAuthRules.approvalCode()
        val now = clock.instant()
        val record = ApprovalCode(
            UUID.randomUUID().toString().take(8), Tokens.hash(OAuthRules.normaliseApprovalCode(code)), now.toString(), now.plus(ttl).toString(),
        )
        store.commitOAuth { tokens, state -> Triple(tokens, prune(state, now).let { it.copy(approvalCodes = it.approvalCodes + record) }, Unit) }
        return code to now.plus(ttl)
    }

    // ---- Authorization ----

    /**
     * Checks the client and redirect URI. A failure here is shown on the page, never redirected,
     * because the redirect URI can't be trusted yet.
     */
    fun client(clientId: String?, redirectUri: String?): OAuthClient {
        val client = store.oauth.clients.firstOrNull { it.id == clientId } ?: throw OAuthException("invalid_client", "unknown client")
        if (redirectUri == null || redirectUri !in client.redirectUris) throw OAuthException("invalid_request", "the redirect URI isn't one this client registered")
        return client
    }

    /** Checks the rest of an `/authorize` request. These errors go back to the client's redirect URI. */
    fun authorizeRequest(
        client: OAuthClient, redirectUri: String, responseType: String?, codeChallenge: String?, method: String?,
        resource: String?, state: String?, expectedResource: String,
    ): AuthorizeRequest {
        if (responseType != "code") throw OAuthException("unsupported_response_type", "response_type must be code")
        if (codeChallenge.isNullOrBlank() || !Regex("^[A-Za-z0-9_-]{43}$").matches(codeChallenge)) throw OAuthException("invalid_request", "a PKCE code_challenge is required")
        if (method != "S256") throw OAuthException("invalid_request", "code_challenge_method must be S256")
        if (resource != null && resource != expectedResource) throw OAuthException("invalid_target", "this server only issues tokens for $expectedResource")
        return AuthorizeRequest(client, redirectUri, state, codeChallenge, expectedResource)
    }

    /** Checks the typed approval code (once, throttled) and returns an authorization code for the redirect. */
    suspend fun approve(req: AuthorizeRequest, approvalCode: String, scopes: Map<Domain, Access>): String {
        approvalFailures.check("too many wrong codes; wait a minute")
        val now = clock.instant()
        val typed = OAuthRules.normaliseApprovalCode(approvalCode)
        val code = OAuthRules.secret("bwac_")
        val ok = store.commitOAuth { tokens, state ->
            val match = state.approvalCodes.firstOrNull {
                it.usedAt == null && Instant.parse(it.expiresAt).isAfter(now) && Tokens.matches(typed, it.hash)
            } ?: return@commitOAuth Triple(tokens, state, false)
            val auth = AuthCode(
                Tokens.hash(code), req.client.id, req.redirectUri, req.codeChallenge, req.resource, scopes, now.plus(AUTH_CODE_TTL).toString(),
            )
            val next = state.copy(
                approvalCodes = state.approvalCodes.map { if (it.id == match.id) it.copy(usedAt = now.toString()) else it },
                authCodes = state.authCodes + auth,
            )
            Triple(tokens, prune(next, now), true)
        }
        if (!ok) {
            approvalFailures.record()
            throw OAuthException("access_denied", "that code is wrong, expired or already used. Run `oauth code` for a new one.")
        }
        return code
    }

    // ---- Tokens ----

    /**
     * Who is calling `/token` or `/revoke`. A client registered with a secret must send it,
     * in the body or as HTTP Basic, whichever it registered.
     */
    fun authenticateClient(clientId: String?, secret: String?): OAuthClient {
        val client = store.oauth.clients.firstOrNull { it.id == clientId } ?: throw OAuthException("invalid_client", "unknown client", 401)
        if (client.secretHash != null && (secret == null || !Tokens.matches(secret, client.secretHash))) {
            throw OAuthException("invalid_client", "client authentication failed", 401)
        }
        return client
    }

    suspend fun exchangeCode(client: OAuthClient, code: String?, redirectUri: String?, verifier: String?, resource: String?): OAuthTokens {
        if (code.isNullOrBlank()) throw OAuthException("invalid_request", "code is required")
        val now = clock.instant()
        val access = Tokens.generate()
        val refresh = OAuthRules.secret("bwr_")
        return store.commitOAuth { tokens, state ->
            val hash = Tokens.hash(code)
            val found = state.authCodes.firstOrNull { it.hash == hash }
                ?: throw OAuthException("invalid_grant", "unknown authorization code")
            if (found.usedAt != null) {
                // A replayed code: whatever it produced may be in the wrong hands, so revoke it (RFC 6749 §4.1.2).
                val used = OAuthException("invalid_grant", "that authorization code was already used")
                val grant = state.grants.firstOrNull { it.id == found.grantId } ?: throw used
                throw OAuthCommit(tokens.filterNot { it.id == grant.tokenId }, state.copy(grants = state.grants - grant), used)
            }
            val burnt = state.copy(authCodes = state.authCodes.map { if (it.hash == hash) it.copy(usedAt = now.toString()) else it })
            fun fail(description: String): Nothing = throw OAuthCommit(tokens, burnt, OAuthException("invalid_grant", description))
            if (found.clientId != client.id) fail("that code was issued to another client")
            if (!Instant.parse(found.expiresAt).isAfter(now)) fail("that authorization code has expired")
            if (redirectUri != found.redirectUri) fail("redirect_uri doesn't match the one used to authorize")
            if (verifier == null || !OAuthRules.validVerifier(verifier) || OAuthRules.s256(verifier) != found.codeChallenge) fail("PKCE verification failed")
            if (resource != null && resource != found.resource) throw OAuthCommit(tokens, burnt, OAuthException("invalid_target", "this code was issued for ${found.resource}"))
            val record = tokenRecord(client, access, found.scopes, found.resource, now)
            val grant = OAuthGrant(
                UUID.randomUUID().toString().take(8), client.id, Tokens.hash(refresh), null, now.plus(REFRESH_TTL).toString(), record.id,
                found.resource, found.scopes, rotate = client.redirectUris.none(OAuthRules::isGoogle), now.toString(),
            )
            val next = burnt.copy(
                authCodes = burnt.authCodes.map { if (it.hash == hash) it.copy(grantId = grant.id) else it },
                grants = burnt.grants + grant,
            )
            Triple(tokens + record, prune(next, now), OAuthTokens(access, expiresIn = ACCESS_TTL.seconds, refreshToken = refresh))
        }
    }

    suspend fun refresh(client: OAuthClient, refreshToken: String?, resource: String?): OAuthTokens {
        if (refreshToken.isNullOrBlank()) throw OAuthException("invalid_request", "refresh_token is required")
        val now = clock.instant()
        val hash = Tokens.hash(refreshToken)
        val access = Tokens.generate()
        val rotated = OAuthRules.secret("bwr_")
        return store.commitOAuth { tokens, state ->
            val reused = state.grants.firstOrNull { it.previousRefreshHash == hash }
            if (reused != null) {
                // A rotated-out refresh token came back: someone else has a copy. Unlink.
                throw OAuthCommit(tokens.filterNot { it.id == reused.tokenId }, state.copy(grants = state.grants - reused), OAuthException("invalid_grant", "that refresh token was already used"))
            }
            val grant = state.grants.firstOrNull { it.refreshHash == hash } ?: throw OAuthException("invalid_grant", "unknown refresh token")
            if (grant.clientId != client.id) throw OAuthException("invalid_grant", "that refresh token belongs to another client")
            if (resource != null && resource != grant.resource) throw OAuthException("invalid_target", "this grant is for ${grant.resource}")
            val old = tokens.firstOrNull { it.id == grant.tokenId }
            if (!Instant.parse(grant.refreshExpiresAt).isAfter(now) || old == null) {
                // Expired, or its token was revoked with `token revoke`: the app has to be linked again.
                throw OAuthCommit(tokens.filterNot { it.id == grant.tokenId }, state.copy(grants = state.grants - grant), OAuthException("invalid_grant", "this link has expired or was revoked"))
            }
            val record = tokenRecord(client, access, grant.scopes, grant.resource, now).copy(id = old.id, name = old.name)
            val refresh = if (grant.rotate) rotated else refreshToken
            val next = grant.copy(
                refreshHash = Tokens.hash(refresh),
                previousRefreshHash = if (grant.rotate) grant.refreshHash else grant.previousRefreshHash,
                refreshExpiresAt = now.plus(REFRESH_TTL).toString(),
            )
            Triple(tokens.map { if (it.id == old.id) record else it }, state.copy(grants = state.grants.map { if (it.id == grant.id) next else it }),
                OAuthTokens(access, expiresIn = ACCESS_TTL.seconds, refreshToken = refresh))
        }
    }

    /**
     * Revokes a linked app by its access or refresh token (RFC 7009). Either one unlinks the whole
     * grant. Only OAuth-issued tokens can be revoked here, never a phone's or a CLI-made token.
     */
    suspend fun revoke(client: OAuthClient?, token: String?) {
        if (token.isNullOrBlank()) return
        val hash = Tokens.hash(token)
        store.commitOAuth { tokens, state ->
            val byAccess = tokens.firstOrNull { it.hash == hash }?.id
            val grant = state.grants.firstOrNull { it.refreshHash == hash || (byAccess != null && it.tokenId == byAccess) }
            if (grant == null || (client != null && grant.clientId != client.id)) return@commitOAuth Triple(tokens, state, Unit)
            Triple(tokens.filterNot { it.id == grant.tokenId }, state.copy(grants = state.grants - grant), Unit)
        }
    }

    // ---- CLI ----

    fun clients(): List<ClientSummary> {
        val state = store.oauth
        val live = store.tokens.map { it.id }.toSet()
        return state.clients.map { c ->
            val grants = state.grants.filter { it.clientId == c.id && it.tokenId in live }
            ClientSummary(c, grants.size, grants.map { it.tokenId })
        }
    }

    /** Removes a client with everything it was given. [key] is its id or its name. */
    suspend fun revokeClient(key: String): List<OAuthClient> = store.commitOAuth { tokens, state ->
        val gone = state.clients.filter { it.id == key }.ifEmpty { state.clients.filter { it.name.equals(key, ignoreCase = true) } }
        val ids = gone.map { it.id }.toSet()
        val grants = state.grants.filter { it.clientId in ids }
        val tokenIds = grants.map { it.tokenId }.toSet()
        Triple(
            tokens.filterNot { it.id in tokenIds },
            state.copy(clients = state.clients - gone.toSet(), grants = state.grants - grants.toSet(), authCodes = state.authCodes.filterNot { it.clientId in ids }),
            gone,
        )
    }

    private fun tokenRecord(client: OAuthClient, token: String, scopes: Map<Domain, Access>, resource: String, now: Instant) = TokenRecord(
        UUID.randomUUID().toString().take(8), "oauth:${client.name}", Tokens.hash(token), scopes, admin = false, createdAt = now.toString(),
        expiresAt = now.plus(ACCESS_TTL).toString(), resource = resource,
    )

    /** Drops dead codes. Used approval codes stay a day, as a record of what was approved when. */
    private fun prune(state: OAuthState, now: Instant) = state.copy(
        approvalCodes = state.approvalCodes.filter { c ->
            if (c.usedAt == null) Instant.parse(c.expiresAt).isAfter(now) else Instant.parse(c.usedAt).isAfter(now.minus(Duration.ofDays(1)))
        },
        authCodes = state.authCodes.filter { Instant.parse(it.expiresAt).isAfter(now.minus(Duration.ofDays(1))) },
        grants = state.grants.filter { Instant.parse(it.refreshExpiresAt).isAfter(now) },
    )

    /** Registration is open to the internet, so clients that never linked are dropped after a day. */
    private fun pruneClients(state: OAuthState, now: Instant): OAuthState {
        val s = prune(state, now)
        val linked = s.grants.map { it.clientId }.toSet()
        return s.copy(clients = s.clients.filter { it.id in linked || Instant.parse(it.createdAt).isAfter(now.minus(Duration.ofDays(1))) })
    }

    /** Thrown inside [commitOAuth] to save a change (a burnt code, a revoked grant) and still fail the request. */
    private class OAuthCommit(val tokens: List<TokenRecord>, val state: OAuthState, val error: OAuthException) : RuntimeException()

    private suspend fun <T> FileStore.commitOAuth(block: (List<TokenRecord>, OAuthState) -> Triple<List<TokenRecord>, OAuthState, T>): T {
        var failure: OAuthException? = null
        val result = updateOAuth<T?> { t, s ->
            try {
                block(t, s)
            } catch (c: OAuthCommit) {
                failure = c.error
                Triple(c.tokens, c.state, null)
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    companion object {
        val ACCESS_TTL: Duration = Duration.ofDays(30)
        /** Extended on every refresh, so a used link never lapses. */
        val REFRESH_TTL: Duration = Duration.ofDays(180)
        val AUTH_CODE_TTL: Duration = Duration.ofMinutes(5)
        const val MAX_CLIENTS = 100

        /** What the approval page grants: everything as proposals, optionally plan and inventory directly. */
        fun scopes(planDirect: Boolean, inventoryDirect: Boolean): Map<Domain, Access> = Tokens.DEFAULT_AGENT_SCOPES +
            listOfNotNull(Domain.PLAN.takeIf { planDirect }, Domain.INVENTORY.takeIf { inventoryDirect }).associateWith { Access.DIRECT }
    }
}
