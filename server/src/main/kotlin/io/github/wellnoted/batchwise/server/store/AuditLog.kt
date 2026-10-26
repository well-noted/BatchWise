package io.github.wellnoted.batchwise.server.store

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * `audit.jsonl` and its archives. Events can be large (a whole import, a
 * 97-food mapping), so only a light index stays in memory, and each entry
 * remembers where its full event is: a byte range of the live file, or a line
 * of an archive. Reading an event seeks to it instead of scanning the log.
 *
 * [rotate] moves old events, unchanged, to `audit-archive/<from>-<to>.jsonl.gz`
 * with a small index beside it, and starts the live file with a marker line
 * saying how many events are archived. Archived events stay readable, so
 * sync and undo work as before, only slower. The marker is written last, so an
 * archive the marker doesn't cover is left over from an interrupted rotation
 * and is removed on the next load.
 */
class AuditLog(dir: Path) {
    private val file = dir.resolve("audit.jsonl")
    private val archiveDir = dir.resolve("audit-archive")
    private val json = Json { encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }
    private val heads = Json { ignoreUnknownKeys = true }

    private sealed interface Where
    private class Live(val offset: Long, val length: Int) : Where
    private class Archived(val file: Path, val line: Int) : Where

    private class Loaded(val entries: MutableList<FileStore.AuditIndex>, val where: MutableList<Where>, val archived: Long)

    /** The fields of an event the index needs; decoding just these skips the large records. */
    @Serializable
    private data class Head(
        val at: String, val actorName: String = "", val summary: String = "", val id: String = "", val seq: Long = 0,
        val keys: List<String> = emptyList(), val undoOf: String? = null, val deviceId: String? = null,
    )

    /** One line of an archive's index. */
    @Serializable
    private data class Row(
        val seq: Long, val id: String, val at: String, val summary: String, val actorName: String,
        val keys: List<String> = emptyList(), val undoOf: String? = null, val deviceId: String? = null, val line: Int,
    )

    @Serializable
    private data class Marker(val auditArchivedThrough: Long)

    @Volatile private var loaded: Loaded? = null

    /** Loads the index on first use, so commands that never touch the log don't read it. */
    private fun log(): Loaded = loaded ?: synchronized(this) { loaded ?: load().also { loaded = it } }

    val entries: List<FileStore.AuditIndex> get() = log().let { l -> synchronized(this) { l.entries.toList() } }

    val lastSeq: Long get() = log().let { l -> synchronized(this) { l.entries.lastOrNull()?.seq ?: 0 } }

    fun append(e: AuditEvent) {
        val l = log()
        val bytes = (json.encodeToString(AuditEvent.serializer(), e) + "\n").toByteArray()
        synchronized(this) {
            val offset = if (Files.exists(file)) Files.size(file) else 0L
            Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            l.entries += FileStore.AuditIndex(e.seq, e.id, e.at, e.summary, e.actorName, e.keys.toSet(), e.undoOf, e.deviceId)
            l.where += Live(offset, bytes.size - 1)
        }
    }

    /** The full events for [pick] (positions in [entries]), in log order, numbered as the index numbers them. */
    fun read(pick: (List<FileStore.AuditIndex>) -> List<Int>): List<AuditEvent> {
        val l = log()
        val (wanted, where) = synchronized(this) { pick(l.entries).sorted().let { p -> p.map { l.entries[it] } to p.map { l.where[it] } } }
        val texts = arrayOfNulls<String>(wanted.size)
        val live = where.withIndex().filter { it.value is Live }
        if (live.isNotEmpty()) FileChannel.open(file, StandardOpenOption.READ).use { ch ->
            for ((i, w) in live) {
                w as Live
                val buf = ByteBuffer.allocate(w.length)
                while (buf.hasRemaining() && ch.read(buf, w.offset + buf.position()) >= 0) Unit
                texts[i] = String(buf.array(), 0, buf.position())
            }
        }
        where.withIndex().filter { it.value is Archived }.groupBy { (it.value as Archived).file }.forEach { (archive, items) ->
            val byLine = items.associate { (it.value as Archived).line to it.index }
            val last = byLine.keys.max()
            GZIPInputStream(Files.newInputStream(archive)).bufferedReader().useLines { lines ->
                // Blank lines don't count, as in scan().
                for ((n, text) in lines.filter { it.isNotEmpty() }.withIndex()) {
                    byLine[n]?.let { texts[it] = text }
                    if (n >= last) break
                }
            }
        }
        return texts.withIndex().mapNotNull { (i, text) ->
            text?.let { runCatching { json.decodeFromString(AuditEvent.serializer(), it) }.getOrNull() }
                ?.copy(seq = wanted[i].seq, id = wanted[i].id)
        }
    }

    class Rotation(val archived: Int, val archive: Path, val bytesBefore: Long, val bytesAfter: Long)

    /**
     * Archives old events when the live file passes [over] bytes, keeping the
     * newest that fit in [keep] bytes (at least one). Run it only while
     * nothing else writes the log, i.e. at start-up.
     */
    fun rotate(over: Long, keep: Long): Rotation? = synchronized(this) {
        if (!Files.exists(file) || Files.size(file) <= over) return null
        val l = log()
        val bytesBefore = Files.size(file)
        // Every line after the marker, decodable or not, with where it starts.
        val lines = mutableListOf<Pair<Long, Int>>()
        scan(file) { offset, bytes -> if (!isMarker(bytes)) lines += offset to bytes.size }
        if (lines.size < 2) return null
        var kept = 0L
        var split = lines.size
        while (split > 1 && kept + lines[split - 1].second + 1 <= keep) { split--; kept += lines[split].second + 1 }
        if (split == lines.size) split = lines.size - 1
        val from = lines.first().first
        val to = lines[split].first
        val start = l.archived
        val end = start + split
        Files.createDirectories(archiveDir)
        val gz = archiveDir.resolve("$start-$end.jsonl.gz")
        val idx = archiveDir.resolve("$start-$end.index.jsonl")

        // The archive, then its index, then the live file with the marker that makes them count.
        writeAtomic(gz) { out -> GZIPOutputStream(out, 1 shl 16).use { z -> copy(from, to, z) } }
        val lineAt = lines.subList(0, split).withIndex().associate { (n, p) -> p.first to n }
        val rows = l.entries.indices.mapNotNull { i ->
            val w = l.where[i] as? Live ?: return@mapNotNull null
            val n = lineAt[w.offset] ?: return@mapNotNull null
            val e = l.entries[i]
            Row(e.seq, e.id, e.at, e.summary, e.actorName, e.keys.toList(), e.undoOf, e.deviceId, n)
        }
        writeAtomic(idx) { out -> out.bufferedWriter().let { w -> rows.forEach { w.write(json.encodeToString(Row.serializer(), it)); w.newLine() }; w.flush() } }
        writeAtomic(file) { out ->
            out.write((json.encodeToString(Marker.serializer(), Marker(end)) + "\n").toByteArray())
            copy(to, Files.size(file), out)
        }
        loaded = null
        log()
        Rotation(split, gz, bytesBefore, Files.size(file))
    }

    private fun load(): Loaded {
        val entries = mutableListOf<FileStore.AuditIndex>()
        val where = mutableListOf<Where>()
        var archived = 0L
        var n = 0L
        if (Files.exists(file)) Files.newInputStream(file).use { input ->
            val first = input.bufferedReader().readLine()
            if (first != null && isMarker(first.toByteArray())) archived = json.decodeFromString(Marker.serializer(), first).auditArchivedThrough
        }
        // Archives the marker covers, oldest first. Anything else is left over from an interrupted rotation.
        archives().forEach { (range, gz) ->
            val idx = gz.resolveSibling("${range.first}-${range.last + 1}.index.jsonl")
            if (range.last + 1 > archived) {
                Files.deleteIfExists(gz); Files.deleteIfExists(idx)
                return@forEach
            }
            val rows = if (Files.exists(idx)) {
                Files.readAllLines(idx).mapNotNull { runCatching { json.decodeFromString(Row.serializer(), it) }.getOrNull() }
            } else {
                // The index is missing: rebuild it from the archive itself.
                GZIPInputStream(Files.newInputStream(gz)).bufferedReader().useLines { lines ->
                    lines.filter { it.isNotEmpty() }.withIndex().mapNotNull { (line, text) ->
                        val h = runCatching { heads.decodeFromString(Head.serializer(), text) }.getOrNull() ?: return@mapNotNull null
                        n = maxOf(n + 1, h.seq)
                        Row(n, h.id.ifEmpty { "legacy-$n" }, h.at, h.summary, h.actorName, h.keys, h.undoOf, h.deviceId, line)
                    }.toList()
                }
            }
            rows.forEach { r ->
                n = r.seq
                entries += FileStore.AuditIndex(r.seq, r.id, r.at, r.summary, r.actorName, r.keys.toSet(), r.undoOf, r.deviceId)
                where += Archived(gz, r.line)
            }
        }
        // Events written before numbering existed get sequential numbers here.
        if (Files.exists(file)) scan(file) { offset, bytes ->
            if (isMarker(bytes)) return@scan
            val h = runCatching { heads.decodeFromString(Head.serializer(), String(bytes)) }.getOrNull() ?: return@scan
            n = maxOf(n + 1, h.seq)
            entries += FileStore.AuditIndex(n, h.id.ifEmpty { "legacy-$n" }, h.at, h.summary, h.actorName, h.keys.toSet(), h.undoOf, h.deviceId)
            where += Live(offset, bytes.size)
        }
        return Loaded(entries, where, archived)
    }

    /** Archives by the range of events they hold, oldest first. */
    private fun archives(): List<Pair<LongRange, Path>> {
        if (!Files.isDirectory(archiveDir)) return emptyList()
        return Files.list(archiveDir).use { files ->
            files.toList().mapNotNull { p ->
                ARCHIVE.matchEntire(p.fileName.toString())?.let { m -> m.groupValues[1].toLong() until m.groupValues[2].toLong() to p }
            }
        }.sortedBy { it.first.first }
    }

    /** Calls [each] with every line of [path] (without its newline) and the byte offset where it starts. */
    private fun scan(path: Path, each: (offset: Long, bytes: ByteArray) -> Unit) {
        Files.newInputStream(path).use { input ->
            val chunk = ByteArray(1 shl 16)
            var line = java.io.ByteArrayOutputStream()
            var lineStart = 0L
            var pos = 0L
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                var from = 0
                for (i in 0 until read) {
                    if (chunk[i] != '\n'.code.toByte()) continue
                    line.write(chunk, from, i - from)
                    if (line.size() > 0) each(lineStart, line.toByteArray())
                    line = java.io.ByteArrayOutputStream()
                    from = i + 1
                    lineStart = pos + i + 1
                }
                line.write(chunk, from, read - from)
                pos += read
            }
            if (line.size() > 0) each(lineStart, line.toByteArray())
        }
    }

    private fun isMarker(bytes: ByteArray) = String(bytes, 0, minOf(bytes.size, 32)).startsWith("""{"auditArchivedThrough":""")

    /** Copies bytes [from, to) of the live file to [out]. */
    private fun copy(from: Long, to: Long, out: OutputStream) {
        FileChannel.open(file, StandardOpenOption.READ).use { ch ->
            val buf = ByteBuffer.allocate(1 shl 16)
            var pos = from
            while (pos < to) {
                buf.clear()
                if (to - pos < buf.capacity()) buf.limit((to - pos).toInt())
                val read = ch.read(buf, pos)
                if (read < 0) break
                out.write(buf.array(), 0, read)
                pos += read
            }
        }
    }

    private fun writeAtomic(target: Path, write: (OutputStream) -> Unit) {
        val tmp = target.resolveSibling(target.fileName.toString() + ".tmp")
        Files.newOutputStream(tmp).use { out -> write(out) }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        val ARCHIVE = Regex("""(\d+)-(\d+)\.jsonl\.gz""")
    }
}
