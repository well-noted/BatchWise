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
 * - `audit.jsonl`: an append-only change log
 *
 * Writes are serialised by a mutex and land atomically (temp file + rename),
 * so a crash never leaves a half-written file. That's enough for one household.
 * The sync engine (milestone M3) moves this to SQLite with a change log.
 */
class FileStore(private val dir: Path) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }
    private val line = Json { encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }
    private val mutex = Mutex()

    private val libraryFile = dir.resolve("library.json")
    private val dataFile = dir.resolve("household.json")
    private val tokensFile = dir.resolve("tokens.json")
    private val auditFile = dir.resolve("audit.jsonl")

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
    }

    /** Applies [block] to the current snapshot under the write lock, persists the result, and returns its value. */
    suspend fun <T> update(audit: AuditEvent? = null, block: (Snapshot) -> Pair<Snapshot, T>): T = mutex.withLock {
        val before = snapshot
        val (after, result) = block(before)
        if (after.library != before.library) writeAtomic(libraryFile, BatchWiseJson.encode(after.library))
        if (after.data != before.data) writeAtomic(dataFile, json.encodeToString(ServerData.serializer(), after.data))
        snapshot = after
        audit?.let { appendAudit(it) }
        result
    }

    suspend fun updateTokens(block: (List<TokenRecord>) -> List<TokenRecord>) = mutex.withLock {
        val next = block(tokens)
        writeAtomic(tokensFile, json.encodeToString(ListSerializer(TokenRecord.serializer()), next))
        tokens = next
    }

    fun readAudit(limit: Int): List<AuditEvent> {
        if (!Files.exists(auditFile)) return emptyList()
        return Files.readAllLines(auditFile).takeLast(limit).mapNotNull {
            runCatching { line.decodeFromString(AuditEvent.serializer(), it) }.getOrNull()
        }
    }

    private fun appendAudit(e: AuditEvent) {
        Files.writeString(
            auditFile, line.encodeToString(AuditEvent.serializer(), e) + "\n",
            StandardOpenOption.CREATE, StandardOpenOption.APPEND,
        )
    }

    private fun <T> read(file: Path, serializer: KSerializer<T>): T? =
        if (Files.exists(file)) json.decodeFromString(serializer, Files.readString(file)) else null

    private fun writeAtomic(file: Path, text: String) {
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        Files.writeString(tmp, text)
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
