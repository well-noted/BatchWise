package io.github.wellnoted.batchwise.server.store

import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.interchange.BatchWiseJson
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.server.CalendarFeed
import io.github.wellnoted.batchwise.server.auth.BrowserLogin
import io.github.wellnoted.batchwise.server.auth.OAuthState
import io.github.wellnoted.batchwise.server.auth.PairingCode
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Plain JSON files in one data directory:
 *
 * - `library.json`: recipes, foods and substitutions, in BatchWise format
 * - `household.json`: people, plan, inventory and matches
 * - `proposals.json`: agent changes awaiting approval
 * - `tokens.json`: hashed access tokens
 * - `pairing.json`: hashed one-time pairing codes
 * - `oauth.json`: OAuth clients, hashed approval and authorization codes, and refresh tokens
 * - `browser-logins.json`: browsers waiting for a phone (or the CLI) to approve their sign-in
 * - `calendar-feeds.json`: subscribed calendar links, with their secrets hashed
 * - `audit.jsonl`: an append-only, numbered change log, which is also the undo record and the sync feed,
 *   with older events moved to `audit-archive/` ([AuditLog])
 *
 * Writes are serialised by a mutex and land atomically (temp file + rename),
 * so a crash never leaves a half-written file. That's enough for one household.
 */
class FileStore(private val dir: Path) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }
    private val mutex = Mutex()

    private val libraryFile = dir.resolve("library.json")
    private val dataFile = dir.resolve("household.json")
    private val tokensFile = dir.resolve("tokens.json")
    private val proposalsFile = dir.resolve("proposals.json")
    private val pairingFile = dir.resolve("pairing.json")
    private val oauthFile = dir.resolve("oauth.json")
    private val browserLoginsFile = dir.resolve("browser-logins.json")
    private val calendarFeedsFile = dir.resolve("calendar-feeds.json")
    private val audit = AuditLog(dir)

    @Volatile
    var snapshot: Snapshot
        private set

    @Volatile
    private var tokensCache: List<TokenRecord> = emptyList()

    @Volatile
    private var tokensStamp: Long = -1

    /**
     * Access tokens. Reloaded when `tokens.json` changes on disk, so tokens
     * created with the CLI work without restarting the server.
     */
    val tokens: List<TokenRecord>
        get() {
            val stamp = stamp(tokensFile)
            if (stamp != tokensStamp) {
                tokensCache = read(tokensFile, ListSerializer(TokenRecord.serializer())) ?: emptyList()
                tokensStamp = stamp
            }
            return tokensCache
        }

    /** Pairing codes, read fresh each time because the CLI writes them too. */
    val pairingCodes: List<PairingCode>
        get() = read(pairingFile, ListSerializer(PairingCode.serializer())) ?: emptyList()

    /** OAuth state, read fresh each time because the CLI writes approval codes and revokes clients. */
    val oauth: OAuthState
        get() = read(oauthFile, OAuthState.serializer()) ?: OAuthState()

    /** Browser sign-ins in progress, read fresh each time because the CLI can approve them. */
    val browserLogins: List<BrowserLogin>
        get() = read(browserLoginsFile, ListSerializer(BrowserLogin.serializer())) ?: emptyList()

    /** Calendar feeds, read fresh each time: there are few, and calendar apps poll rarely. */
    val calendarFeeds: List<CalendarFeed>
        get() = read(calendarFeedsFile, ListSerializer(CalendarFeed.serializer())) ?: emptyList()

    suspend fun <T> updateCalendarFeeds(block: (List<CalendarFeed>) -> Pair<List<CalendarFeed>, T>): T = mutex.withLock {
        val (next, result) = block(calendarFeeds)
        writeAtomic(calendarFeedsFile, json.encodeToString(ListSerializer(CalendarFeed.serializer()), next))
        result
    }

    @Volatile
    var proposals: List<Proposal>
        private set

    init {
        Files.createDirectories(dir)
        snapshot = Snapshot(
            library = if (Files.exists(libraryFile)) BatchWiseJson.decode(Files.readString(libraryFile)) else BatchWiseDocument(generator = "batchwise-server"),
            data = read(dataFile, HouseholdData.serializer()) ?: HouseholdData(),
        )
        proposals = read(proposalsFile, ListSerializer(Proposal.serializer())) ?: emptyList()
    }

    /** A light index of the audit log. Full events (which can be large, e.g. a whole import) stay on disk. */
    data class AuditIndex(
        val seq: Long, val id: String, val at: String, val summary: String, val actorName: String,
        val keys: Set<String>, val undoOf: String?, val deviceId: String?,
    )

    val lastSeq: Long get() = audit.lastSeq

    /** A read-only view of the audit index, oldest first. */
    val auditIndex: List<AuditIndex> get() = audit.entries

    /**
     * Moves old audit events to a gzip archive once `audit.jsonl` passes
     * [over] bytes, keeping the newest [keep] bytes live. Archived events can
     * still be read, undone and synced. Only the server runs this, at start,
     * before anything else writes.
     */
    fun rotateAudit(over: Long = 64L shl 20, keep: Long = 16L shl 20) = audit.rotate(over, keep)

    /**
     * Applies changes atomically: computes each change's inverse, keys and
     * whole-record form against the state just before it, persists the
     * result, and appends a numbered audit event. [proposalsUpdate] runs inside the same lock, e.g.
     * to mark the proposal these changes came from as approved.
     */
    suspend fun commit(
        actorId: String, actorName: String, summary: String, changes: List<Change>,
        at: String, proposalId: String? = null, undoOf: String? = null, deviceId: String? = null,
        proposalsUpdate: ((List<Proposal>) -> List<Proposal>)? = null,
    ): AuditEvent = mutex.withLock {
        val before = snapshot
        var s = before
        val inverses = mutableListOf<List<Change>>()
        val records = mutableListOf<Change>()
        val keys = linkedSetOf<String>()
        for (c in changes) {
            keys += c.keys(s)
            inverses += c.inverse(s)
            records += c.wholeRecords(s)
            s = c.apply(s)
        }
        persist(before, s)
        proposalsUpdate?.let { writeProposals(it(proposals)) }
        val event = AuditEvent(
            at = at, actorId = actorId, actorName = actorName, summary = summary,
            changes = changes.map { it.describe() }, proposalId = proposalId,
            id = UUID.randomUUID().toString(), seq = lastSeq + 1,
            applied = records, inverse = inverses.asReversed().flatten(), keys = keys.toList(),
            undoOf = undoOf, deviceId = deviceId,
        )
        appendAudit(event)
        snapshot = s
        event
    }

    /** One batch for [commitAll]. */
    data class Pending(val actorId: String, val actorName: String, val summary: String, val changes: List<Change>, val at: String, val deviceId: String? = null)

    /**
     * Commits several batches under one lock with a single write of the data
     * files. Each batch still becomes its own numbered audit event. This keeps
     * a phone's first sync, hundreds of batches, from rewriting the whole
     * library once per batch.
     */
    suspend fun commitAll(pending: List<Pending>): List<AuditEvent> = mutex.withLock {
        val before = snapshot
        var s = before
        val events = pending.mapIndexed { i, p ->
            val inverses = mutableListOf<List<Change>>()
            val records = mutableListOf<Change>()
            val keys = linkedSetOf<String>()
            for (c in p.changes) {
                keys += c.keys(s)
                inverses += c.inverse(s)
                records += c.wholeRecords(s)
                s = c.apply(s)
            }
            AuditEvent(
                at = p.at, actorId = p.actorId, actorName = p.actorName, summary = p.summary,
                changes = p.changes.map { it.describe() }, id = UUID.randomUUID().toString(), seq = lastSeq + 1 + i,
                applied = records, inverse = inverses.asReversed().flatten(), keys = keys.toList(), deviceId = p.deviceId,
            )
        }
        persist(before, s)
        events.forEach(::appendAudit)
        snapshot = s
        events
    }

    /** The current state together with the sequence number it reflects, read consistently. */
    suspend fun versioned(): Pair<Long, Snapshot> = mutex.withLock { lastSeq to snapshot }

    /** Applies [block] to the current snapshot under the write lock without auditing (bookkeeping only). */
    suspend fun <T> update(block: (Snapshot) -> Pair<Snapshot, T>): T = mutex.withLock {
        val before = snapshot
        val (after, result) = block(before)
        persist(before, after)
        snapshot = after
        result
    }

    private fun persist(before: Snapshot, after: Snapshot) {
        if (after.library != before.library) writeAtomic(libraryFile, BatchWiseJson.encode(after.library))
        if (after.data != before.data) writeAtomic(dataFile, json.encodeToString(HouseholdData.serializer(), after.data))
    }

    suspend fun updateProposals(block: (List<Proposal>) -> List<Proposal>) = mutex.withLock { writeProposals(block(proposals)) }

    private fun writeProposals(next: List<Proposal>) {
        writeAtomic(proposalsFile, json.encodeToString(ListSerializer(Proposal.serializer()), next))
        proposals = next
    }

    suspend fun updateTokens(block: (List<TokenRecord>) -> List<TokenRecord>) = mutex.withLock { writeTokens(block(tokens)) }

    /** Updates tokens and pairing codes together, e.g. to redeem a code for a new device token. */
    suspend fun <T> updateAuth(block: (List<TokenRecord>, List<PairingCode>) -> Triple<List<TokenRecord>, List<PairingCode>, T>): T =
        mutex.withLock {
            val (t, p, result) = block(tokens, pairingCodes)
            writeAtomic(pairingFile, json.encodeToString(ListSerializer(PairingCode.serializer()), p))
            writeTokens(t)
            result
        }

    /** Updates tokens and OAuth state together, e.g. to swap a linked app's token on refresh. */
    suspend fun <T> updateOAuth(block: (List<TokenRecord>, OAuthState) -> Triple<List<TokenRecord>, OAuthState, T>): T =
        mutex.withLock {
            val before = tokens
            val (t, o, result) = block(before, oauth)
            writeAtomic(oauthFile, json.encodeToString(OAuthState.serializer(), o))
            if (t != before) writeTokens(t)
            result
        }

    /** Updates tokens and browser sign-ins together, e.g. to hand an approved browser its device token. */
    suspend fun <T> updateBrowserLogins(block: (List<TokenRecord>, List<BrowserLogin>) -> Triple<List<TokenRecord>, List<BrowserLogin>, T>): T =
        mutex.withLock {
            val before = tokens
            val (t, l, result) = block(before, browserLogins)
            writeAtomic(browserLoginsFile, json.encodeToString(ListSerializer(BrowserLogin.serializer()), l))
            if (t != before) writeTokens(t)
            result
        }

    private fun writeTokens(next: List<TokenRecord>) {
        writeAtomic(tokensFile, json.encodeToString(ListSerializer(TokenRecord.serializer()), next))
        tokensCache = next
        tokensStamp = stamp(tokensFile)
    }

    private fun stamp(file: Path): Long = if (Files.exists(file)) Files.getLastModifiedTime(file).toMillis() xor Files.size(file) else 0

    /** The newest [limit] events. */
    fun readAudit(limit: Int): List<AuditEvent> = audit.read { all -> (maxOf(0, all.size - limit) until all.size).toList() }

    fun auditAfter(seq: Long, limit: Int): List<AuditEvent> =
        audit.read { all -> all.indices.filter { all[it].seq > seq }.take(limit) }

    fun auditEvent(id: String): AuditEvent? = audit.read { all -> listOfNotNull(all.indexOfFirst { it.id == id }.takeIf { it >= 0 }) }.firstOrNull()

    private fun appendAudit(e: AuditEvent) = audit.append(e)

    private fun <T> read(file: Path, serializer: KSerializer<T>): T? =
        if (Files.exists(file)) json.decodeFromString(serializer, Files.readString(file)) else null

    private fun writeAtomic(file: Path, text: String) {
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        Files.writeString(tmp, text)
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
