package io.github.wellnoted.batchwise.core.interchange

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Substitution
import io.github.wellnoted.batchwise.core.recipe.SubstitutionFeedback
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The BatchWise interchange document, used for backup, sharing recipe sets and
 * dataset imports. See docs/FORMAT.md.
 *
 * Every section is optional, so a file can be a single recipe or a full
 * library. People and plans are deliberately left out. They hold personal
 * data and go through sync, not shared files.
 */
@Serializable
data class BatchWiseDocument(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val generator: String? = null,
    val foods: List<Food> = emptyList(),
    val recipes: List<Recipe> = emptyList(),
    val substitutions: List<Substitution> = emptyList(),
    val substitutionFeedback: List<SubstitutionFeedback> = emptyList(),
    val macroProfiles: List<MacroProfile> = emptyList(),
    val dayTemplates: List<DayTemplate> = emptyList(),
) {
    companion object {
        const val FORMAT = "batchwise"
        const val VERSION = 1
    }
}

class UnsupportedDocumentException(message: String) : IllegalArgumentException(message)

object BatchWiseJson {
    private val json = Json {
        ignoreUnknownKeys = true // newer minor additions must not break older readers
        // Write defaults out so a file keeps its meaning if a default changes in a later version.
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
        classDiscriminator = "kind"
    }

    fun encode(doc: BatchWiseDocument): String =
        json.encodeToString(BatchWiseDocument.serializer(), doc.copy(format = BatchWiseDocument.FORMAT, version = BatchWiseDocument.VERSION))

    fun decode(text: String): BatchWiseDocument {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw UnsupportedDocumentException("not a JSON object") }
        val format = root["format"]?.jsonPrimitive?.content
        if (format != BatchWiseDocument.FORMAT) throw UnsupportedDocumentException("not a BatchWise document (format=$format)")
        val version = root["version"]?.jsonPrimitive?.intOrNull
            ?: throw UnsupportedDocumentException("missing version")
        if (version > BatchWiseDocument.VERSION) {
            throw UnsupportedDocumentException("document version $version is newer than this app supports (${BatchWiseDocument.VERSION}); update BatchWise")
        }
        return json.decodeFromJsonElement(BatchWiseDocument.serializer(), root)
    }
}
