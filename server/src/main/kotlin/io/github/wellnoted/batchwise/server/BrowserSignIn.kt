package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.server.auth.BrowserLogin
import io.github.wellnoted.batchwise.server.auth.OAuthRules
import io.github.wellnoted.batchwise.server.auth.PairingCode
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import java.net.URI
import java.net.URLDecoder
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** A device token just issued to a browser. [token] goes into its session cookie and nowhere else. */
class IssuedBrowser(val token: String, val record: TokenRecord)

/** A QR sign-in the browser has started. [secret] goes into its `bw_login` cookie; [code] into the QR. */
class StartedLogin(val id: String, val code: String, val secret: String, val expiresAt: Instant)

/**
 * Signs browsers in as household devices, either with a short code from
 * `pair --browser` (or another signed-in browser) or by a phone scanning the
 * QR the browser shows. Each browser gets its own device token, like a paired
 * phone, so it can be listed and revoked on its own. With a `personId` it is
 * that member's profile session; without, the household's.
 */
class BrowserSignIn(private val store: FileStore, private val clock: Clock = Clock.systemUTC()) {
    // Wrong codes, typed or scanned, like wrong pairing codes.
    private val failures = Throttle(10, Duration.ofMinutes(1), clock)
    // QR sign-ins anyone on the network can start. They cost a file write each.
    private val starts = Throttle(30, Duration.ofMinutes(1), clock)

    /** A short code to type into a browser's sign-in screen. Only its hash is stored. */
    suspend fun createCode(createdBy: String, personId: String? = null, ttl: Duration = Duration.ofMinutes(10)): Pair<String, Instant> {
        require(!ttl.isNegative && ttl <= Duration.ofHours(1)) { "browser codes last at most an hour" }
        val code = OAuthRules.approvalCode()
        val now = clock.instant()
        val record = PairingCode(
            UUID.randomUUID().toString().take(8), Tokens.hash(OAuthRules.normaliseApprovalCode(code)), now.toString(), now.plus(ttl).toString(),
            createdBy, personId = personId, forBrowser = true,
        )
        store.updateAuth { tokens, codes -> Triple(tokens, codes.filter { live(it, now) } + record, Unit) }
        return code to now.plus(ttl)
    }

    /**
     * Redeems a typed browser code, or a pasted `batchwise://pair?…` link from
     * `batchwise-server pair` or a phone's "add another phone". Each works once.
     */
    suspend fun redeemCode(input: String, deviceName: String): IssuedBrowser {
        failures.check("too many sign-in attempts; wait a minute")
        val now = clock.instant()
        val pairingSecret = pairingLinkCode(input.trim())
        val typed = OAuthRules.normaliseApprovalCode(input)
        val issued = store.updateAuth { tokens, codes ->
            val match = codes.firstOrNull { c ->
                c.usedAt == null && Instant.parse(c.expiresAt).isAfter(now) &&
                    if (c.forBrowser) pairingSecret == null && typed.isNotEmpty() && Tokens.matches(typed, c.hash)
                    else pairingSecret != null && Tokens.matches(pairingSecret, c.hash)
            } ?: return@updateAuth Triple(tokens, codes, null)
            val issued = issue(deviceName, match.personId, now)
            val used = codes.map { if (it.id == match.id) it.copy(usedAt = now.toString(), tokenId = issued.record.id) else it }
            Triple(tokens + issued.record, used.filter { live(it, now) }, issued)
        }
        if (issued == null) {
            failures.record()
            throw IllegalArgumentException("that code is wrong, expired or already used")
        }
        return issued
    }

    /** Starts a QR sign-in. The browser keeps [StartedLogin.secret]; the QR carries the id and the short code. */
    suspend fun startLogin(deviceName: String, ttl: Duration = Duration.ofMinutes(5)): StartedLogin {
        starts.check("too many sign-ins started; wait a minute")
        starts.record()
        val now = clock.instant()
        val code = OAuthRules.approvalCode()
        val secret = OAuthRules.secret("bwl_")
        val login = BrowserLogin(
            UUID.randomUUID().toString().replace("-", "").take(16), Tokens.hash(OAuthRules.normaliseApprovalCode(code)), Tokens.hash(secret),
            cleanName(deviceName), now.toString(), now.plus(ttl).toString(),
        )
        store.updateBrowserLogins { tokens, logins -> Triple(tokens, logins.filter { Instant.parse(it.expiresAt).isAfter(now) } + login, Unit) }
        return StartedLogin(login.id, code, secret, now.plus(ttl))
    }

    /**
     * A signed-in phone (or `pair --approve`) approves the browser showing [code].
     * [id] is the login from the QR; the CLI finds it by the code alone.
     * [personId] picks the profile; [defaultPerson] (the approving phone's own) is used otherwise.
     */
    suspend fun approve(approvedBy: String, id: String?, code: String, personId: String?, defaultPerson: String?, household: Boolean = false): BrowserLogin {
        failures.check("too many sign-in attempts; wait a minute")
        val now = clock.instant()
        val typed = OAuthRules.normaliseApprovalCode(code)
        val person = if (household) null else personId ?: defaultPerson
        if (person != null && store.snapshot.data.household.person(person) == null) throw IllegalArgumentException("no household member '$person'")
        val approved = store.updateBrowserLogins { tokens, logins ->
            val match = logins.firstOrNull {
                (id == null || it.id == id) && it.approvedAt == null && Instant.parse(it.expiresAt).isAfter(now) && Tokens.matches(typed, it.codeHash)
            } ?: return@updateBrowserLogins Triple(tokens, logins, null)
            val done = match.copy(approvedAt = now.toString(), approvedBy = approvedBy, personId = person)
            Triple(tokens, logins.map { if (it.id == match.id) done else it }, done)
        }
        if (approved == null) {
            failures.record()
            throw IllegalArgumentException("no browser is waiting with that code; it may have expired")
        }
        return approved
    }

    /**
     * The browser asks whether it has been approved. Null while it waits. Once approved,
     * the login is used up and the browser gets its device token.
     */
    suspend fun collect(id: String, secret: String?): IssuedBrowser? {
        val now = clock.instant()
        return store.updateBrowserLogins { tokens, logins ->
            val login = logins.firstOrNull { it.id == id && Instant.parse(it.expiresAt).isAfter(now) }
                ?: throw NotFoundException("sign-in (it may have expired; start again)")
            if (secret == null || !Tokens.matches(secret, login.secretHash)) throw ForbiddenException("this sign-in was started in another browser")
            if (login.approvedAt == null) return@updateBrowserLogins Triple(tokens, logins, null)
            val issued = issue(login.deviceName, login.personId, now)
            Triple(tokens + issued.record, logins.filter { it.id != id && Instant.parse(it.expiresAt).isAfter(now) }, issued)
        }
    }

    private fun issue(deviceName: String, personId: String?, now: Instant): IssuedBrowser {
        val token = Tokens.generate()
        val record = TokenRecord(
            UUID.randomUUID().toString().take(8), cleanName(deviceName), Tokens.hash(token), Tokens.parseScopes(listOf("all=direct")),
            admin = true, createdAt = now.toString(), personId = personId?.takeIf { store.snapshot.data.household.person(it) != null },
            browser = true,
        )
        return IssuedBrowser(token, record)
    }

    private fun cleanName(name: String) = name.filter { !it.isISOControl() }.trim().take(60).ifEmpty { "browser" }

    // Same rule as Devices: live codes, and used ones for a day as a record.
    private fun live(c: PairingCode, now: Instant) =
        if (c.usedAt == null) Instant.parse(c.expiresAt).isAfter(now) else Instant.parse(c.usedAt).isAfter(now.minus(Duration.ofDays(1)))

    /** The secret from a pasted `batchwise://pair?…&code=bwp_…` link, or a bare `bwp_…` code. */
    private fun pairingLinkCode(input: String): String? {
        if (input.startsWith("bwp_")) return input
        if (!input.startsWith("batchwise://pair")) return null
        val query = runCatching { URI(input).rawQuery }.getOrNull() ?: return null
        return query.split('&').firstOrNull { it.startsWith("code=") }?.let { URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
    }
}
