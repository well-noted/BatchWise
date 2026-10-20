package io.github.wellnoted.batchwise.server.store

import io.github.wellnoted.batchwise.core.cart.CartPush
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.interchange.BatchWiseJson
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/** Household-private state. The shareable library lives in [Snapshot.library]. */
@Serializable
data class ServerData(
    val household: Household = Household(),
    val plan: List<PlanEntry> = emptyList(),
    val inventory: List<InventoryItem> = emptyList(),
    val proposals: List<Proposal> = emptyList(),
    /** What each shopping list has already sent to store carts. */
    val cartPushes: List<CartPush> = emptyList(),
    /** Confirmed ingredient name → food id choices, so each name is only asked about once. */
    val ingredientMatches: Map<String, String> = emptyMap(),
)

data class Snapshot(val library: BatchWiseDocument, val data: ServerData)

/**
 * Plain JSON files in one data directory:
 *
 * - `library.json`: recipes, foods and substitutions, in BatchWise format
 * - `household.json`: people, plan, inventory and proposals
 * - `tokens.json`: hashed access tokens
 * - `audit.jsonl`: an append-only, numbered change log, which is also the undo record and the sync feed
 *
 * Writes are serialised by a mutex and land atomically (temp file + rename),
 * so a crash never leaves a half-written file. That's enough for one household.
 */
class FileStore(private val dir: Path) {
    private companion object {
        val SEQ = Regex(""""seq":(\d+)""")
    }

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }
    private val line = Json { encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }
    private val mutex = Mutex()

    private val libraryFile = dir.resolve("library.json")
    private val dataFile = dir.resolve("household.json")
    private val tokensFile = dir.resolve("tokens.json")
    private val auditFile = dir.resolve("audit.jsonl")
    private val index = mutableListOf<AuditIndex>()

    @Volatile
    var snapshot: Snapshot
        private set

    @Volatile
    var tokens: List<TokenRecord>
        private set

    init {
        Files.createDirectories(dir)
        snapshot = Snapshot(
            library = if (Files.exists(libraryFile)) BatchWiseJson.decode(Files.readString(libraryFile)) else BatchWiseDocument(generator = "batchwise-server"),
            data = read(dataFile, ServerData.serializer()) ?: ServerData(),
        )
        tokens = read(tokensFile, ListSerializer(TokenRecord.serializer())) ?: emptyList()
        // Rebuild the audit index. Events written before numbering existed get sequential numbers here.
        var n = 0L
        auditEvents { _, _ -> true }.forEach { e ->
            n = maxOf(n + 1, e.seq)
            index += AuditIndex(n, e.id.ifEmpty { "legacy-$n" }, e.at, e.summary, e.actorName, e.keys.toSet(), e.undoOf, e.deviceId)
        }
    }

    /** A light index of the audit log. Full events (which can be large, e.g. a whole import) stay on disk. */
    data class AuditIndex(
        val seq: Long, val id: String, val at: String, val summary: String, val actorName: String,
        val keys: Set<String>, val undoOf: String?, val deviceId: String?,
    )

    val lastSeq: Long get() = index.lastOrNull()?.seq ?: 0

    /** A read-only view of the audit index, oldest first. */
    val auditIndex: List<AuditIndex> get() = synchronized(index) { index.toList() }

    /**
     * Applies changes atomically: computes each change's inverse and keys
     * against the state just before it, persists the result, and appends a
     * numbered audit event. [then] runs on the final state inside the same
     * lock, e.g. to mark a proposal decided.
     */
    suspend fun commit(
        actorId: String, actorName: String, summary: String, changes: List<Change>,
        at: String, proposalId: String? = null, undoOf: String? = null, deviceId: String? = null,
        then: (Snapshot) -> Snapshot = { it },
    ): AuditEvent = mutex.withLock {
        val before = snapshot
        var s = before
        val inverses = mutableListOf<List<Change>>()
        val keys = linkedSetOf<String>()
        for (c in changes) {
            keys += c.keys(s)
            inverses += c.inverse(s)
            s = c.apply(s)
        }
        s = then(s)
        persist(before, s)
        val event = AuditEvent(
            at = at, actorId = actorId, actorName = actorName, summary = summary,
            changes = changes.map { it.describe() }, proposalId = proposalId,
            id = UUID.randomUUID().toString(), seq = lastSeq + 1,
            applied = changes, inverse = inverses.asReversed().flatten(), keys = keys.toList(),
            undoOf = undoOf, deviceId = deviceId,
        )
        appendAudit(event)
        snapshot = s
        event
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
        if (after.data != before.data) writeAtomic(dataFile, json.encodeToString(ServerData.serializer(), after.data))
    }

    suspend fun updateTokens(block: (List<TokenRecord>) -> List<TokenRecord>) = mutex.withLock {
        val next = block(tokens)
        writeAtomic(tokensFile, json.encodeToString(ListSerializer(TokenRecord.serializer()), next))
        tokens = next
    }

    fun readAudit(limit: Int): List<AuditEvent> {
        val from = index.size - limit
        return auditEvents { _, i -> i >= from }
    }

    fun auditAfter(seq: Long, limit: Int): List<AuditEvent> {
        val wanted = index.filter { it.seq > seq }.take(limit).map { it.seq }.toSet()
        return auditEvents { e, _ -> e in wanted }
    }

    fun auditEvent(id: String): AuditEvent? {
        val seq = index.firstOrNull { it.id == id }?.seq ?: return null
        return auditEvents { e, _ -> e == seq }.firstOrNull()
    }

    /** Streams the audit file, decoding only lines whose seq (and line number) pass [keep]. */
    private fun auditEvents(keep: (seq: Long, lineNo: Int) -> Boolean): List<AuditEvent> {
        if (!Files.exists(auditFile)) return emptyList()
        val out = mutableListOf<AuditEvent>()
        Files.newBufferedReader(auditFile).useLines { lines ->
            lines.forEachIndexed { i, l ->
                val seq = SEQ.find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                if (keep(seq, i)) runCatching { line.decodeFromString(AuditEvent.serializer(), l) }.getOrNull()?.let(out::add)
            }
        }
        return out
    }

    private fun appendAudit(e: AuditEvent) {
        Files.writeString(
            auditFile, line.encodeToString(AuditEvent.serializer(), e) + "\n",
            StandardOpenOption.CREATE, StandardOpenOption.APPEND,
        )
        synchronized(index) { index += AuditIndex(e.seq, e.id, e.at, e.summary, e.actorName, e.keys.toSet(), e.undoOf, e.deviceId) }
    }

    private fun <T> read(file: Path, serializer: KSerializer<T>): T? =
        if (Files.exists(file)) json.decodeFromString(serializer, Files.readString(file)) else null

    private fun writeAtomic(file: Path, text: String) {
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        Files.writeString(tmp, text)
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
