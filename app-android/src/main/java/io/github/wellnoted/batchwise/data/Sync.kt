package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.state.ProposalView
import io.github.wellnoted.batchwise.core.state.SyncBatch
import io.github.wellnoted.batchwise.core.state.SyncChanges
import io.github.wellnoted.batchwise.core.state.SyncPhotos
import io.github.wellnoted.batchwise.core.state.SyncPush
import io.github.wellnoted.batchwise.core.state.SyncPushResult
import io.github.wellnoted.batchwise.core.state.SyncSnapshot
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlinx.serialization.KSerializer
import io.github.wellnoted.batchwise.core.state.SyncEvent
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

// Wire types (SyncSnapshot, SyncPush, ProposalView, ...) come from core/state/SyncWire.kt, shared with the server.

/** How the client reaches the server. Swappable so tests can talk to an in-process server. */
interface SyncTransport {
    fun get(path: String): String
    fun post(path: String, body: String): String

    /** The raw bytes of [path], e.g. a recipe photo. */
    fun getBytes(path: String): ByteArray = throw UnsupportedOperationException("this transport can't download files")

    /** Sends [body] as the request body of a PUT to [path] with the given content type, e.g. a recipe photo. */
    fun putBytes(path: String, contentType: String, body: ByteArray): String = throw UnsupportedOperationException("this transport can't upload files")
}

class SyncHttpException(val code: Int, message: String) : IOException(message)

/**
 * Turns what a person typed into the address sync will use: trims it, adds http:// when there is
 * no scheme, and drops trailing slashes. Null when it can't be a server address.
 */
fun normalizeServerUrl(text: String): String? {
    val t = text.trim().trimEnd('/')
    if (t.isEmpty()) return null
    val withScheme = if (Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(t)) t else "http://$t"
    val url = runCatching { URL(withScheme) }.getOrNull() ?: return null
    if (url.protocol != "http" && url.protocol != "https") return null
    if (url.host.isNullOrBlank()) return null
    return withScheme
}

/** "name.ts.net:8484 (resolved to 100.1.2.3)", so a DNS problem shows in the error. */
internal fun describeTarget(baseUrl: String): String {
    val url = runCatching { URL(baseUrl) }.getOrNull() ?: return baseUrl
    val port = if (url.port != -1) url.port else url.defaultPort
    val resolved = try {
        java.net.InetAddress.getAllByName(url.host).joinToString(", ") { it.hostAddress ?: "?" }
    } catch (e: Exception) {
        "DNS lookup failed"
    }
    return "Couldn't connect to ${url.host}:$port (resolved to $resolved)"
}

/** HTTP with a bearer token. No extra libraries: the payloads are plain JSON. */
class HttpTransport(baseUrl: String, private val token: String, private val readTimeoutMs: Int = 120_000) : SyncTransport {
    private val base = baseUrl.trim().trimEnd('/').let { if (it.endsWith("/api")) it else "$it/api" }

    override fun get(path: String) = request("GET", path, null).toString(Charsets.UTF_8)
    override fun post(path: String, body: String) = request("POST", path, body).toString(Charsets.UTF_8)
    override fun getBytes(path: String) = request("GET", path, null, "image/*,*/*", MAX_DOWNLOAD_BYTES)
    override fun putBytes(path: String, contentType: String, body: ByteArray) =
        exchange("PUT", path, body, "application/json", contentType).toString(Charsets.UTF_8)

    private fun request(method: String, path: String, body: String?, accept: String = "application/json", maxBytes: Int = Int.MAX_VALUE): ByteArray =
        exchange(method, path, body?.toByteArray(Charsets.UTF_8), accept, "application/json; charset=utf-8", maxBytes)

    private fun exchange(method: String, path: String, body: ByteArray?, accept: String, contentType: String, maxBytes: Int = Int.MAX_VALUE): ByteArray = try {
        // A name lookup through a VPN's DNS (Tailscale's) sometimes fails once and works a moment later: try again before giving up.
        var attempt = 0
        while (true) {
            try {
                return exchangeOnce(method, path, body, accept, contentType, maxBytes)
            } catch (e: java.net.UnknownHostException) {
                if (++attempt >= DNS_ATTEMPTS) throw e
                Thread.sleep(DNS_RETRY_MS * attempt)
            }
        }
        @Suppress("UNREACHABLE_CODE") ByteArray(0)
    } catch (e: SyncHttpException) {
        throw e
    } catch (e: IOException) {
        throw IOException("${describeTarget(base)}: ${e.message ?: e::class.simpleName}", e)
    }

    private fun exchangeOnce(method: String, path: String, body: ByteArray?, accept: String, contentType: String, maxBytes: Int = Int.MAX_VALUE): ByteArray {
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = readTimeoutMs
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", accept)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            // A download bigger than the cap is refused before it is read, so one huge photo can't use up the phone's memory.
            if (code in 200..299 && c.contentLengthLong > maxBytes) throw SyncHttpException(413, "HTTP 413 from $path: ${c.contentLengthLong / (1024 * 1024)} MB is over the ${maxBytes / (1024 * 1024)} MB a phone will download")
            val bytes = (if (code in 200..299) c.inputStream else c.errorStream)?.use { readAtMost(it, maxBytes, path) } ?: ByteArray(0)
            if (code !in 200..299) throw SyncHttpException(code, "HTTP $code from $path: ${bytes.toString(Charsets.UTF_8).take(300)}")
            return bytes
        } finally {
            c.disconnect()
        }
    }
}

private const val DNS_ATTEMPTS = 4
private const val DNS_RETRY_MS = 1_500L

/** The largest photo or file a phone downloads into memory. */
internal const val MAX_DOWNLOAD_BYTES = 16 * 1024 * 1024

private fun readAtMost(input: java.io.InputStream, max: Int, path: String): ByteArray {
    if (max == Int.MAX_VALUE) return input.readBytes()
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        if (out.size() + n > max) throw SyncHttpException(413, "HTTP 413 from $path: over the ${max / (1024 * 1024)} MB a phone will download")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** One change from the server's history (GET /api/audit). */
@Serializable
data class ServerChange(
    val id: String, val at: String, val actorName: String, val summary: String,
    val proposalId: String? = null, val undone: Boolean = false, val undoable: Boolean = false, val byAssistant: Boolean = false,
)

/** GET /api/health. TODO(core): the server's own Health type isn't shared. */
@Serializable
data class ServerHealth(val status: String = "", val recipes: Int = 0, val people: Int = 0, val usdaFoods: Int = 0, val warnings: List<String> = emptyList())

@Serializable
data class SyncReport(
    val at: String,
    val tookSnapshot: Boolean = false,
    val pushedBatches: Int = 0,
    val pulledEvents: Int = 0,
    val skippedOwnEvents: Int = 0,
    val lastSeq: Long = 0,
    /** Human-readable conflict notes, e.g. a batch the server skipped because someone else changed the same thing later. */
    val conflicts: List<String> = emptyList(),
    val error: String? = null,
)

/**
 * The device side of docs/SYNC.md: push the outbox (unpushed change_log
 * batches), then pull events after lastSeq and apply them.
 *
 * The device's own events come back in the feed. They're skipped, since
 * they're already applied here, unless an event pulled earlier in the same
 * pass touched the same records. Then the own event is re-applied so the
 * local result matches the server's order. That saves re-downloading big
 * batches such as an import.
 */
class SyncClient(
    private val store: Store,
    private val transport: SyncTransport,
    private val deviceId: String,
    /** Where recipe photos from the server are saved. Null: photos aren't downloaded. */
    private val imagesDir: File? = defaultImagesDir,
) {

    fun sync(now: () -> String = { java.time.Instant.now().toString() }, photoBudgetMs: Long = QUICK_DOWNLOAD_BUDGET_MS): SyncReport {
        val report = syncOnce(now)
        refreshHealth(); refreshProposals(); downloadPhotos(photoBudgetMs)
        // Photos only this phone has go up, and their pointers with them in the same sync.
        return if (shareLocalPhotos() > 0 && !report.tookSnapshot) {
            val after = syncOnce(now)
            after.copy(pushedBatches = report.pushedBatches + after.pushedBatches, pulledEvents = report.pulledEvents + after.pulledEvents,
                skippedOwnEvents = report.skippedOwnEvents + after.skippedOwnEvents, conflicts = report.conflicts + after.conflicts)
        } else report
    }

    /**
     * Uploads the recipe photos that exist only on this phone (picked or taken here, imported
     * from another app, or from a chat) to the server and points the recipes at them, so every
     * phone gets them ([PhotoSync.shareLocal]). Returns how many pointers it committed (they
     * still have to be pushed). Offline, or a server that can't take photos, is not an error: it
     * is tried again next sync. Says how it went in [shareStatus].
     */
    fun shareLocalPhotos(budgetMs: Long = SHARE_BUDGET_MS): Int {
        if (imagesDir == null) return 0
        return try {
            val result = PhotoSync.shareLocal(store, PhotoSync.Uploader.over(transport), budgetMs)
            if (result.describe().isNotBlank()) store.setMeta(META_SHARE_STATUS, result.describe())
            else if (store.meta(META_SHARE_STATUS) != null) store.setMeta(META_SHARE_STATUS, "")
            result.shared
        } catch (e: Exception) {
            store.setMeta(META_SHARE_STATUS, "Couldn't share photos: ${e.message ?: e}")
            0
        }
    }

    /**
     * Fetches the photos the server points recipes at, and says how it went in [photoStatus].
     * A failure leaves them for the next sync and never fails this one. The first time after an
     * upgrade, and whenever this phone has no photo pointers, it also asks the server what it has
     * ([checkPhotos]), because the sync feed may already have been read past those changes.
     */
    fun downloadPhotos(budgetMs: Long = QUICK_DOWNLOAD_BUDGET_MS) {
        val checkedAt = if (store.meta(META_PHOTOS_CHECKED) == null) 0L else store.meta(META_PHOTOS_CHECKED_AT)?.toLongOrNull() ?: 1L
        // The first time, with no pointers at all, and then now and again: the feed may have gone past photo changes.
        if (checkedAt == 0L || System.currentTimeMillis() - checkedAt > RECHECK_EVERY_MS ||
            (store.photoPointers().isEmpty() && store.inventoryPhotoPointers().isEmpty())
        ) {
            checkServerPhotos(budgetMs)
            return
        }
        val dir = imagesDir ?: return
        try {
            val result = PhotoSync.run(store, dir, ::fetchPhoto, budgetMs, ::reportProgress)
            noteLeft(result)
            if (result.downloaded + result.removed + result.failed > 0 || result.left > 0) setPhotoStatus(result.describe())
        } catch (e: Exception) {
            setPhotoStatus("Couldn't check photos: ${e.message ?: e}")
        } catch (e: OutOfMemoryError) {
            // Photos never fail the sync: the rest of this sync stands, and the next run carries on.
            setPhotoStatus("Photos paused: the phone ran low on memory. They'll continue on the next sync.")
        }
    }

    private var lastProgressAt = 0L

    /** "Downloading photos: 120 of 4,600", saved so the sync screen shows it while the work goes on. */
    private fun reportProgress(done: Int, total: Int) {
        val now = System.currentTimeMillis()
        if (done < total && now - lastProgressAt < 1000) return
        lastProgressAt = now
        store.setMeta(META_PHOTO_STATUS, "Downloading photos: $done of $total")
    }

    /** Remembers how many photos are still to come, so the sync worker knows to come back for them. */
    private fun noteLeft(result: PhotoSync.Result) = store.setMeta(META_PHOTOS_LEFT, (result.left + result.failed).toString())

    /**
     * Asks the server which photo each recipe has, makes this phone's pointers match, and
     * downloads the ones that differ. Returns the plain status line it also saves for the sync screen.
     */
    fun checkPhotos(budgetMs: Long = QUICK_DOWNLOAD_BUDGET_MS): String {
        val line = checkServerPhotos(budgetMs)
        if (shareLocalPhotos() > 0) runCatching { syncOnce { java.time.Instant.now().toString() } }
        return line
    }

    private fun checkServerPhotos(budgetMs: Long): String {
        val dir = imagesDir ?: return setPhotoStatus("Couldn't check photos: this phone has nowhere to keep them")
        val line = try {
            val server = serverPhotos()
            val result = PhotoSync.reconcile(store, dir, server.recipeImages, ::fetchPhoto, server.inventoryImages, budgetMs, ::reportProgress)
            noteLeft(result)
            // Done once the server's answer is in. A download that failed is retried by every sync.
            store.setMeta(META_PHOTOS_CHECKED, "1")
            store.setMeta(META_PHOTOS_CHECKED_AT, System.currentTimeMillis().toString())
            if (result.downloaded + result.removed + result.failed + result.left == 0) "Photos are up to date (${server.recipeImages.size + server.inventoryImages.size} on the server)" else result.describe()
        } catch (e: Exception) {
            "Couldn't check photos: ${e.message ?: e}"
        } catch (e: OutOfMemoryError) {
            "Photos paused: the phone ran low on memory. They'll continue on the next sync."
        }
        return setPhotoStatus(line)
    }

    /** The server's recipe photo map: the small endpoint, or the snapshot for a server that doesn't have it yet. */
    private fun serverPhotos(): SyncPhotos = try {
        decode(transport.get("/sync/photos"), SyncPhotos.serializer())
    } catch (e: SyncHttpException) {
        if (e.code != 404) throw e
        decode(transport.get("/sync/snapshot"), SyncSnapshot.serializer()).let { SyncPhotos(it.seq, it.data.recipeImages, it.data.inventoryImages) }
    }

    /** A photo's bytes by SHA-256, from GET /api/images/{sha256}. */
    private fun fetchPhoto(sha256: String): ByteArray = transport.getBytes("/images/$sha256")

    private fun setPhotoStatus(line: String): String {
        store.setMeta(META_PHOTO_STATUS, line)
        return line
    }

    /**
     * Keeps the server's warnings (e.g. no food database) on the phone, so the
     * sync screen and the assistant can show them without asking again.
     */
    fun refreshHealth() {
        val health = runCatching { decode(transport.get("/health"), ServerHealth.serializer()) }.getOrNull() ?: return
        store.setMeta(META_WARNINGS, AppJson.encodeToString(ListSerializer(String.serializer()), health.warnings))
    }

    private fun syncOnce(now: () -> String): SyncReport {
        var lastSeq = store.meta(META_LAST_SEQ)?.toLongOrNull()
        val takeSnapshot = lastSeq == null && store.isEmpty()
        // Eaten marks from before they synced go up with this push, unless the server's state replaces this phone's.
        if (!takeSnapshot) store.shareLocalEaten()
        if (takeSnapshot) {
            val snap = decode(transport.get("/sync/snapshot"), SyncSnapshot.serializer())
            store.replaceWith(Snapshot(snap.library, snap.data))
            store.setMeta(META_LAST_SEQ, snap.seq.toString())
            return SyncReport(now(), tookSnapshot = true, lastSeq = snap.seq)
        }
        lastSeq = lastSeq ?: 0
        val conflicts = mutableListOf<String>()
        var pushed = 0
        var pulled = 0
        var skipped = 0
        val unknownKinds = mutableListOf<String>()
        // Batches the server refused to read because of a kind it doesn't know. They stay queued, unsent and unmarked, and are tried again next sync.
        val held = linkedSetOf<Long>()
        fun report(): SyncReport {
            if (unknownKinds.isNotEmpty()) {
                conflicts += "${unknownKinds.size} change(s) from a newer version of BatchWise were skipped (${unknownKinds.distinct().joinToString()}). Update the app to get them."
            }
            if (held.isNotEmpty()) {
                conflicts += "${held.size} change batch(es) are waiting on this phone because they hold a change the server doesn't know yet. They stay queued and go out once the server or the app is updated."
            }
            return SyncReport(now(), false, pushed, pulled, skipped, lastSeq!!, conflicts)
        }
        fun push(groups: List<List<Store.OutboxBatch>>): SyncPushResult = decode(
            transport.post(
                "/sync/push",
                AppJson.encodeToString(SyncPush.serializer(), SyncPush(deviceId, lastSeq!!, groups.map { g -> SyncBatch(g.first().summary, g.last().at, g.flatMap { it.changes }) })),
            ),
            SyncPushResult.serializer(),
        )
        // Push then pull, repeated while edits keep arriving mid-sync.
        repeat(MAX_ROUNDS) {
            val outbox = store.outbox(PUSH_BATCHES).filter { it.localId !in held }
            if (outbox.isNotEmpty()) {
                // A stored batch with a kind this build can't read is still sent, exactly as stored: never dropped, never rewritten.
                outbox.forEach { b ->
                    b.changes.filterIsInstance<Change.Unknown>().forEach { log.warning("Outgoing batch '${b.summary}' holds change kind '${it.kind}', which this version doesn't know; sending it as stored") }
                }
                var groups = coalesce(outbox)
                val result: SyncPushResult? = try {
                    push(groups)
                } catch (e: SyncHttpException) {
                    // A server that doesn't know a kind rejects the whole push (400). Hold back only the batches that carry one, so the rest still go out.
                    val unreadable = outbox.filter { b -> b.changes.any { it is Change.Unknown } }
                    if (e.code != 400 || unreadable.isEmpty()) throw e
                    log.warning("The server refused the push (${e.message?.take(200)}); holding back ${unreadable.size} batch(es) with a change it may not know: ${unreadable.joinToString { it.summary }}")
                    held += unreadable.map { it.localId }
                    groups = coalesce(outbox.filter { it.localId !in held })
                    if (groups.isEmpty()) null else push(groups)
                }
                if (result != null) {
                    val skippedByServer = result.conflicts.filter { it.winner == "server" }.map { it.batch }.toSet()
                    val seqs = result.applied.iterator()
                    store.markPushed(groups.flatMapIndexed { i, g -> val seq = if (i in skippedByServer) null else seqs.next(); g.map { it.localId to seq } })
                    result.conflicts.forEach { c ->
                        conflicts += if (c.winner == "server") "“${c.summary}” wasn't applied: a newer change elsewhere touched the same thing, and that one was kept."
                        else "“${c.summary}” replaced an older change made elsewhere."
                    }
                    pushed += groups.sumOf { it.size }
                }
            }
            val touched = hashSetOf<String>()
            while (true) {
                val page = decodeChanges(transport.get("/sync/changes?after=$lastSeq&limit=$PULL_EVENTS"))
                unknownKinds += page.skipped
                if (page.events.isEmpty()) break
                store.batched {
                    for (e in page.events) {
                        val own = if (e.deviceId == deviceId) store.keysForServerSeq(e.seq) else null
                        if (own != null && own.none(touched::contains)) {
                            skipped++
                        } else {
                            touched += store.applyRemote(e.changes)
                            pulled++
                        }
                        lastSeq = e.seq
                        store.setMeta(META_LAST_SEQ, e.seq.toString())
                    }
                }
            }
            if (store.outboxSize() <= held.size) return report()
        }
        return report()
    }

    /** A one-use pairing code for another phone (POST /api/pairing). */
    fun createPairing(minutes: Int): PairingOffer =
        decode(transport.post("/pairing?minutes=$minutes", "{}"), PairingOffer.serializer())

    // ---- Proposals (agents' changes awaiting approval) ----

    fun pendingProposals(): List<ProposalView> =
        decode(transport.get("/proposals?status=pending"), ListSerializer(ProposalView.serializer())).also { list ->
            setPendingCount(store, list.size)
            setPending(store, list.map { Pending(it.id, it.summary, it.actorName) })
        }

    /** Keeps the number waiting on the phone, for the Shopping tab's badge. */
    fun refreshProposals() {
        runCatching { pendingProposals() }
    }

    /**
     * Approves or rejects. An approved proposal becomes a server event, which the next pull applies here.
     * Approving fails with HTTP 409 when it changed since or can't be applied; [force] approves it anyway.
     */
    fun decide(id: String, approve: Boolean, force: Boolean = false) {
        transport.post("/proposals/${URLEncoder.encode(id, "UTF-8")}/${if (approve) "approve" else "reject"}" + if (force) "?force=true" else "", "{}")
    }

    /** Takes a decision back: the proposal waits again, and an approved one's change is undone on the server. */
    fun reopen(id: String) {
        transport.post("/proposals/${URLEncoder.encode(id, "UTF-8")}/reopen", "{}")
    }

    /** The server's recent changes, newest first (GET /api/audit). */
    fun serverHistory(limit: Int = 50): List<ServerChange> =
        decode(transport.get("/audit?limit=$limit"), ListSerializer(ServerChange.serializer()))

    /** Undoes a change on the server; the next pull brings the undo here. */
    fun undoOnServer(auditId: String) {
        transport.post("/audit/${URLEncoder.encode(auditId, "UTF-8")}/undo", "{}")
    }

    /**
     * Joins runs of batches with the same summary (an import or a matching
     * pass logs hundreds) into fewer pushes, up to [MAX_CHANGES_PER_PUSH]
     * changes each. The server writes its whole library per event, so this
     * matters. Undo or "Plan dinner" edits keep their own batch.
     */
    private fun coalesce(batches: List<Store.OutboxBatch>): List<List<Store.OutboxBatch>> {
        val out = mutableListOf<MutableList<Store.OutboxBatch>>()
        for (b in batches) {
            val last = out.lastOrNull()
            if (last != null && last.first().summary == b.summary && last.sumOf { it.changes.size } + b.changes.size <= MAX_CHANGES_PER_PUSH) last += b
            else out += mutableListOf(b)
        }
        return out
    }

    private fun <T> decode(text: String, s: KSerializer<T>): T = AppJson.decodeFromString(s, text)

    /** A page of server events, and the kind of each change in it that this build couldn't use (skipped, never applied). */
    private class ChangesPage(val events: List<SyncEvent>, val skipped: List<String>)

    /**
     * Decodes a page of events one change at a time. A change kind this build doesn't know
     * (added by a newer server or app) reads as [Change.Unknown] ([ChangeJson], through [AppJson]).
     * It is logged and left out of what gets applied, rather than failing the whole page, which
     * would stall sync on that page forever. The event still counts as seen, so the position
     * moves past it and the changes around it still apply. A known kind that is malformed is
     * skipped the same way, as "unreadable".
     */
    private fun decodeChanges(text: String): ChangesPage {
        val root = AppJson.parseToJsonElement(text).jsonObject
        val skipped = mutableListOf<String>()
        val events = root["events"]!!.jsonArray.map { el ->
            val o = el.jsonObject
            val seq = o["seq"]?.toString() ?: "?"
            val changes = o["changes"]?.jsonArray.orEmpty().mapNotNull { c ->
                val change: Change? = try {
                    AppJson.decodeFromJsonElement(Change.serializer(), c)
                } catch (e: Exception) {
                    log.warning("Skipped an unreadable change in server event $seq: ${e.message?.take(200)}")
                    skipped += "unreadable"
                    null
                }
                if (change is Change.Unknown) {
                    log.warning("Skipped change kind '${change.kind}' in server event $seq: this version of BatchWise doesn't know it")
                    skipped += change.kind
                    null
                } else change
            }
            AppJson.decodeFromJsonElement(SyncEvent.serializer(), JsonObject(o + ("changes" to JsonArray(emptyList())))).copy(changes = changes)
        }
        return ChangesPage(events, skipped)
    }

    companion object {
        private val log = java.util.logging.Logger.getLogger("BatchWise.Sync")

        /** Set once by the app at start, so every client made by [configured] saves photos in the app's images folder. */
        @Volatile var defaultImagesDir: File? = null

        const val META_URL = "sync_url"
        const val META_TOKEN = "sync_token"
        const val META_DEVICE = "sync_device_id"
        const val META_LAST_SEQ = "sync_last_seq"
        const val META_REPORT = "sync_last_report"
        const val META_WARNINGS = "sync_server_warnings"
        const val META_PHOTOS_CHECKED = "sync_photos_checked"
        const val META_PHOTOS_CHECKED_AT = "sync_photos_checked_at"
        const val META_PHOTO_STATUS = "sync_photo_status"
        const val META_SHARE_STATUS = "sync_photo_share_status"
        const val META_PHOTOS_LEFT = "sync_photos_left"

        /** A sync run for a screen or a chat spends this long on photo downloads; the sync worker takes longer. */
        const val QUICK_DOWNLOAD_BUDGET_MS = 45_000L
        const val WORKER_DOWNLOAD_BUDGET_MS = 240_000L

        /** Asks the server what photos it has at least this often, in case the sync feed missed some. */
        const val RECHECK_EVERY_MS = 6 * 60 * 60 * 1000L

        /** Photos waiting to be downloaded (or that failed) after the last run. */
        fun photosLeft(store: Store): Int = store.meta(META_PHOTOS_LEFT)?.toIntOrNull() ?: 0

        /** Longest one sync spends sending this phone's own photos up. The rest goes on the next sync. */
        const val SHARE_BUDGET_MS = 120_000L

        /** How the last photo download or check went, as one plain line. Null before any ran. */
        fun photoStatus(store: Store): String? = store.meta(META_PHOTO_STATUS)?.takeIf { it.isNotBlank() }

        /** How sending this phone's own photos to the server went, e.g. "40 photos shared, 4,500 to go". Null when there is nothing to say. */
        fun shareStatus(store: Store): String? = store.meta(META_SHARE_STATUS)?.takeIf { it.isNotBlank() }

        const val META_PENDING = "sync_pending_proposals"
        private const val META_PENDING_LIST = "pending_proposals"

        /** Proposals waiting for a person when the phone last asked (prices from receipts, agents' edits). */
        fun pendingCount(store: Store): Int = store.meta(META_PENDING)?.toIntOrNull() ?: 0

        /** A proposal waiting for approval, as last seen from the server. */
        @kotlinx.serialization.Serializable
        data class Pending(val id: String, val summary: String, val actorName: String)

        fun pending(store: Store): List<Pending> = store.meta(META_PENDING_LIST)?.takeIf { it.isNotBlank() }
            ?.let { runCatching { AppJson.decodeFromString(ListSerializer(Pending.serializer()), it) }.getOrNull() }.orEmpty()

        fun setPending(store: Store, list: List<Pending>) {
            val json = AppJson.encodeToString(ListSerializer(Pending.serializer()), list)
            if (store.meta(META_PENDING_LIST) != json) store.setMeta(META_PENDING_LIST, json)
        }

        /** Forgets one locally once it's decided, before the server is asked again. */
        fun dropPending(store: Store, id: String) {
            setPending(store, pending(store).filter { it.id != id })
            setPendingCount(store, pending(store).size)
        }

        fun setPendingCount(store: Store, n: Int) {
            if (pendingCount(store) != n) store.setMeta(META_PENDING, n.toString())
        }

        /** What the server last said needs attention, e.g. "no food database". */
        fun warnings(store: Store): List<String> = store.meta(META_WARNINGS)?.takeIf { it.isNotBlank() }
            ?.let { runCatching { AppJson.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull() }.orEmpty()

        /** Logged batches read per push request. An import batch holds 25 recipes; see [coalesce]. */
        const val PUSH_BATCHES = 40L
        const val MAX_CHANGES_PER_PUSH = 250
        const val PULL_EVENTS = 20
        private const val MAX_ROUNDS = 50

        fun deviceId(store: Store): String = store.meta(META_DEVICE) ?: ("phone-" + UUID.randomUUID().toString().take(8)).also { store.setMeta(META_DEVICE, it) }

        /** A client for the configured server, or null when sync isn't set up. */
        fun configured(store: Store): SyncClient? {
            val url = store.meta(META_URL)?.takeIf { it.isNotBlank() } ?: return null
            val token = store.meta(META_TOKEN)?.takeIf { it.isNotBlank() } ?: return null
            return SyncClient(store, HttpTransport(url, token), deviceId(store))
        }
    }
}
