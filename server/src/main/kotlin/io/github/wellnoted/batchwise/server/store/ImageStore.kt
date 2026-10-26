package io.github.wellnoted.batchwise.server.store

import io.github.wellnoted.batchwise.core.state.ImageHash
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** A photo the server won't keep. [status] is the HTTP status to answer with. */
class ImageRejected(val status: Int, message: String) : RuntimeException(message)

/**
 * Recipe photos, one file per image named by the SHA-256 of its bytes, in a
 * single directory. The name is the proof of the contents, so the same photo
 * from two phones is stored once and a stored photo never changes.
 */
class ImageStore(private val dir: Path, val maxBytes: Int) {
    enum class Kind(val mime: String) { JPEG("image/jpeg"), PNG("image/png"), WEBP("image/webp") }

    /** Written by [put]: whether this call stored the photo, or it was already there. */
    data class Put(val sha256: String, val size: Int, val created: Boolean)

    init {
        Files.createDirectories(dir)
    }

    fun path(sha256: String): Path? = sha256.takeIf(ImageHash::isValid)?.let { dir.resolve(it) }?.takeIf { Files.isRegularFile(it) }

    fun has(sha256: String) = path(sha256) != null

    fun size(sha256: String): Long? = path(sha256)?.let { Files.size(it) }

    /** The kind of a stored photo, from its first bytes. */
    fun kind(sha256: String): Kind? = path(sha256)?.let { p ->
        Files.newInputStream(p).use { sniff(it.readNBytes(12)) }
    }

    /** Of [hashes], those not stored here. Anything that isn't a SHA-256 counts as missing. */
    fun missing(hashes: Collection<String>): List<String> = hashes.distinct().filterNot(::has)

    /**
     * Stores [bytes] under [sha256]. The bytes must really be a JPEG, PNG or
     * WebP (and the same kind as [declared], if given) and must hash to [sha256].
     */
    fun put(sha256: String, declared: Kind?, bytes: ByteArray): Put {
        if (!ImageHash.isValid(sha256)) throw ImageRejected(400, "the address must be a lowercase SHA-256 in hex (64 characters)")
        if (bytes.isEmpty()) throw ImageRejected(400, "empty body")
        if (bytes.size > maxBytes) throw ImageRejected(413, "photos can be at most ${maxBytes / 1024} KB")
        val kind = sniff(bytes) ?: throw ImageRejected(415, "the body is not a JPEG, PNG or WebP image")
        if (declared != null && declared != kind) throw ImageRejected(415, "the body is ${kind.mime}, not ${declared.mime}")
        val actual = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        if (actual != sha256) throw ImageRejected(422, "the bytes hash to $actual, not $sha256")
        val target = dir.resolve(sha256)
        if (Files.isRegularFile(target)) return Put(sha256, bytes.size, created = false)
        val tmp = dir.resolve(".upload-${UUID.randomUUID()}")
        try {
            Files.write(tmp, bytes)
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
        return Put(sha256, bytes.size, created = true)
    }

    companion object {
        fun kindOfMime(contentType: String?): Kind? =
            contentType?.substringBefore(';')?.trim()?.lowercase()?.let { m -> Kind.entries.firstOrNull { it.mime == m } }

        /** What the first bytes say the file is. A Content-Type header is a claim; this is the check. */
        fun sniff(head: ByteArray): Kind? = when {
            head.size >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte() -> Kind.JPEG
            head.size >= 8 && head.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) -> Kind.PNG
            head.size >= 12 && String(head, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(head, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> Kind.WEBP
            else -> null
        }

        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
