package io.github.wellnoted.batchwise.server.web

import io.ktor.http.ContentType
import io.ktor.http.withCharset
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The browser app's files, from `web/` in the server jar (built by `:web:webApp`), each
 * read once with its gzip copy and a SHA-256 ETag.
 *
 * Served by hand rather than with Ktor's `staticResources`: jar entries all carry
 * Gradle's fixed 1980 date, and Ktor answers a browser's `If-Modified-Since` with a
 * 304 on that date alone, so after an update browsers kept running the old app.
 * Here only the content hash decides.
 */
class AppFiles(private val loader: ClassLoader = AppFiles::class.java.classLoader, private val root: String = "web") {
    class File(val bytes: ByteArray, val gzip: ByteArray?, val etag: String, val type: ContentType)

    private val cache = ConcurrentHashMap<String, Result<File>>()

    /** The file at [path] under `/app/`, or null. Never anything outside the app's folder. */
    fun get(path: String): File? {
        val clean = path.ifEmpty { "index.html" }
        if (!safe(clean)) return null
        return cache.getOrPut(clean) { runCatching { load(clean) } }.getOrNull()
    }

    private fun load(path: String): File {
        val bytes = loader.getResourceAsStream("$root/$path")?.use { it.readBytes() } ?: throw NoSuchElementException(path)
        val gzip = loader.getResourceAsStream("$root/$path.gz")?.use { it.readBytes() }
        val etag = "\"" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } + "\""
        return File(bytes, gzip, etag, typeOf(path))
    }

    private fun safe(path: String) =
        path.split('/').none { it.isEmpty() || it == "." || it == ".." } && path.all { it.isLetterOrDigit() || it in "._-/" }

    private fun typeOf(path: String): ContentType = when (path.substringAfterLast('.')) {
        "html" -> ContentType.Text.Html.withCharset(Charsets.UTF_8)
        "css" -> ContentType.Text.CSS.withCharset(Charsets.UTF_8)
        "mjs", "js" -> ContentType.Text.JavaScript.withCharset(Charsets.UTF_8)
        "svg" -> ContentType.Image.SVG
        "png" -> ContentType.Image.PNG
        "json" -> ContentType.Application.Json
        else -> ContentType.Text.Plain.withCharset(Charsets.UTF_8)
    }
}
