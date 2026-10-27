package io.github.wellnoted.batchwise.data

import java.io.File

/**
 * A photo sent to the assistant becomes the picture of a recipe it saves in
 * that turn ("here's my breakfast, save it as a recipe"). Only recipes with
 * no picture yet get one, and the picture stays on this phone: photos
 * aren't shared between phones until photo sync.
 */
object ChatPhotos {
    /** "Save recipe 'Fried Egg Toast' (fried-egg-toast)": the id the server's action names. */
    private val SAVED_ID = Regex("""\(([^()\s]+)\)\s*$""")

    fun savedIdFromSummary(summary: String): String? = SAVED_ID.find(summary)?.groupValues?.get(1)

    /**
     * Copies [photo] to [imagesDir] as each of [recipeIds]' picture, where it
     * has none. Returns the titles that got it.
     */
    fun attach(store: Store, imagesDir: File, recipeIds: Collection<String>, photo: File): List<String> {
        if (!photo.isFile) return emptyList()
        return recipeIds.distinct().mapNotNull { id ->
            val recipe = store.recipe(id) ?: return@mapNotNull null
            if (store.imagePath(id) != null) return@mapNotNull null
            imagesDir.mkdirs()
            val file = File(imagesDir, "chat-${id.filter { it.isLetterOrDigit() || it == '-' }}-${System.currentTimeMillis()}.jpg")
            runCatching { photo.copyTo(file, overwrite = true) }.getOrNull() ?: return@mapNotNull null
            store.setImagePath(id, file.path)
            recipe.title
        }
    }
}
