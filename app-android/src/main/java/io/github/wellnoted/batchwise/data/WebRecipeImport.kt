package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.interchange.RecipeFiles
import io.github.wellnoted.batchwise.core.importing.web.SchemaOrgRecipeParser
import io.github.wellnoted.batchwise.core.importing.web.WebImportResult
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Recipes from a web page. Most recipe sites publish schema.org Recipe data
 * for search engines, and [SchemaOrgRecipeParser] reads it. The page's
 * recipes then come in like a recipe file's: the same preview, keep both or
 * replace, ingredient matching and one Undo (see [RecipeTransfer]).
 */
object WebRecipeImport {
    private const val MAX_PAGE = 5 * 1024 * 1024
    private const val MAX_PHOTO = 8 * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private val LINK = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)

    /** The page's recipes from [html], read from [url]. [photo] fetches a picture as bytes and media type, or null. */
    fun preview(store: Store, html: String, url: String, photo: (String) -> Pair<ByteArray, String>?): RecipeTransfer.Preview {
        val found = SchemaOrgRecipeParser.parse(html, url) as? WebImportResult.Found
            ?: throw IllegalArgumentException("This page doesn't share its recipe in a way BatchWise can read. Try the recipe's own page, or ask the assistant to read it.")
        val photos = found.recipes.mapNotNull { r ->
            r.imageRef?.let { ref -> runCatching { photo(ref) }.getOrNull()?.let { r.id to it } }
        }.toMap()
        return RecipeTransfer.preview(store, RecipeFiles.export(found.recipes, photos = photos, generator = url))
    }

    /** Fetches the page at [text] (a link, or shared text with a link in it) and reads it. Blocks: call it off the main thread. */
    fun fetch(store: Store, text: String): RecipeTransfer.Preview {
        val url = link(text) ?: throw IllegalArgumentException("That doesn't look like a web address.")
        val (page, _) = get(url, "text/html,application/xhtml+xml", MAX_PAGE)
        return preview(store, page.decodeToString(), url) { ref ->
            get(ref, "image/jpeg,image/png,image/webp", MAX_PHOTO).takeIf { (_, type) -> type.startsWith("image/") }
        }
    }

    /** The first web address in [text]; a bare "example.com/soup" gets https:// in front. */
    fun link(text: String): String? {
        val t = text.trim()
        LINK.find(t)?.let { return it.value.trimEnd('.', ',', ')', '"', '\'') }
        return if (t.isNotEmpty() && ' ' !in t && '.' in t) "https://$t" else null
    }

    /** The body and media type at [url], following redirects, at most [limit] bytes. */
    private fun get(url: String, accept: String, limit: Int): Pair<ByteArray, String> {
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            val u = URL(current)
            require(u.protocol == "http" || u.protocol == "https") { "Only web pages (http or https) can be imported." }
            val c = (u.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) BatchWise")
                setRequestProperty("Accept", accept)
            }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    current = c.getHeaderField("Location")?.let { URL(u, it).toString() } ?: error("The page sent us elsewhere without saying where.")
                    return@repeat
                }
                if (code !in 200..299) error("The site answered with an error ($code).")
                val out = ByteArrayOutputStream()
                c.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > limit) error("The page is too big to read.")
                    }
                }
                return out.toByteArray() to (c.contentType?.substringBefore(';')?.trim()?.lowercase() ?: "")
            } finally {
                c.disconnect()
            }
        }
        error("The page kept sending us elsewhere.")
    }
}
