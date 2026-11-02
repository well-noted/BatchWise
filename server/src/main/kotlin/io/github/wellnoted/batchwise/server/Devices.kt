package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.state.SyncSnapshot
import io.github.wellnoted.batchwise.server.auth.Pairing
import io.github.wellnoted.batchwise.server.auth.PairingCode
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import kotlinx.serialization.Serializable
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

class TooManyAttemptsException(message: String) : RuntimeException(message)

@Serializable
data class PairingOffer(
    /** The secret. It's shown once, inside [uri]. */
    val code: String,
    /** What goes in the QR code. */
    val uri: String,
    val serverUrl: String,
    val expiresAt: String,
    /** The QR as an SVG image, ready to display. */
    val qrSvg: String? = null,
    /** Set for a household invite: the member the new phone belongs to. */
    val personId: String? = null,
)

@Serializable
data class PairedDevice(
    val token: String,
    val deviceId: String,
    val deviceName: String,
    val serverName: String,
    /** From a household invite: who this phone belongs to. Null if none was given or they've since been removed. */
    val personId: String? = null,
    val personName: String? = null,
    /** The full household, when the phone asked for it, so it's in sync the moment it pairs. */
    val snapshot: SyncSnapshot? = null,
)

@Serializable
data class DeviceView(
    val id: String,
    val name: String,
    val admin: Boolean,
    val createdAt: String,
    val scopes: Map<String, String>,
    val personId: String? = null,
    /** A browser signed in to the web app, rather than a phone or an assistant. */
    val browser: Boolean = false,
)

/** Phone pairing and device management. */
class Devices(private val store: FileStore, private val clock: Clock = Clock.systemUTC()) {
    // A pairing code is 256 bits, so guessing is hopeless. The throttle just keeps a misbehaving client from hammering the server.
    private val failures = ArrayDeque<Instant>()
    private val maxFailuresPerMinute = 10

    suspend fun createPairing(
        createdBy: String,
        serverUrl: String,
        serverName: String,
        ttl: Duration = Duration.ofMinutes(10),
        personId: String? = null,
    ): PairingOffer {
        require(serverUrl.startsWith("http://") || serverUrl.startsWith("https://")) { "server URL must start with http:// or https://" }
        require(!ttl.isNegative && ttl <= Duration.ofHours(1)) { "pairing codes last at most an hour" }
        val code = Pairing.newCode()
        val now = clock.instant()
        val record = PairingCode(UUID.randomUUID().toString().take(8), Tokens.hash(code), now.toString(), now.plus(ttl).toString(), createdBy, personId = personId)
        store.updateAuth { tokens, codes -> Triple(tokens, prune(codes, now) + record, Unit) }
        return PairingOffer(code, Pairing.uri(serverUrl, code, serverName, personId), serverUrl, record.expiresAt, personId = personId)
    }

    /** Exchanges a pairing code for a new device token. Each code works once, before it expires. */
    suspend fun redeem(code: String, deviceName: String, serverName: String): PairedDevice {
        val now = clock.instant()
        synchronized(failures) {
            while (failures.isNotEmpty() && failures.first().isBefore(now.minusSeconds(60))) failures.removeFirst()
            if (failures.size >= maxFailuresPerMinute) throw TooManyAttemptsException("too many pairing attempts; wait a minute")
        }
        val name = deviceName.trim().take(60).ifEmpty { "phone" }
        val issued = store.updateAuth { tokens, codes ->
            // Browser codes are short and typed; only /api/web/session takes them.
            val match = codes.firstOrNull { !it.forBrowser && it.usedAt == null && Instant.parse(it.expiresAt).isAfter(now) && Tokens.matches(code, it.hash) }
                ?: return@updateAuth Triple(tokens, codes, null)
            val token = Tokens.generate()
            val record = TokenRecord(
                UUID.randomUUID().toString().take(8), name, Tokens.hash(token), Tokens.parseScopes(listOf("all=direct")),
                admin = true, createdAt = now.toString(), personId = match.personId,
            )
            val used = codes.map { if (it.id == match.id) it.copy(usedAt = now.toString(), tokenId = record.id) else it }
            Triple(tokens + record, prune(used, now), token to record)
        }
        if (issued == null) {
            synchronized(failures) { failures.addLast(now) }
            throw IllegalArgumentException("that pairing code is invalid, expired or already used")
        }
        return PairedDevice(issued.first, issued.second.id, issued.second.name, serverName, personId = issued.second.personId)
    }

    fun list(): List<DeviceView> = store.tokens.map { t ->
        DeviceView(t.id, t.name, t.admin, t.createdAt, t.scopes.entries.associate { it.key.name.lowercase() to it.value.name.lowercase() }, t.personId, t.browser)
    }

    /** Renames a device. A phone can always rename itself; household devices can rename any. */
    suspend fun rename(principal: Principal, id: String, name: String): DeviceView? {
        if (id != principal.id && !principal.admin) throw ForbiddenException("only household devices can rename other devices")
        val clean = name.trim().take(60)
        require(clean.isNotEmpty()) { "name can't be empty" }
        val renamed = store.updateAuth { tokens, codes ->
            if (tokens.none { it.id == id }) return@updateAuth Triple(tokens, codes, false)
            Triple(tokens.map { if (it.id == id) it.copy(name = clean) else it }, codes, true)
        }
        return if (renamed) list().first { it.id == id } else null
    }

    suspend fun revoke(principal: Principal, id: String): Boolean {
        if (!principal.admin) throw ForbiddenException("only household devices can revoke access")
        return store.updateAuth { tokens, codes ->
            val next = tokens.filterNot { it.id == id }
            Triple(next, codes, next.size < tokens.size)
        }
    }

    /** Keeps codes that are still live, plus used ones for a day, as a record of what paired when. */
    private fun prune(codes: List<PairingCode>, now: Instant) = codes.filter { c ->
        val expires = Instant.parse(c.expiresAt)
        if (c.usedAt == null) expires.isAfter(now) else Instant.parse(c.usedAt).isAfter(now.minus(Duration.ofDays(1)))
    }
}
