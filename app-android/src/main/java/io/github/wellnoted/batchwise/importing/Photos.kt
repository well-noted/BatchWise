package io.github.wellnoted.batchwise.importing

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.DocumentsContract
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.max

/** Copies export photos into app-private storage, downscaled. */
class PhotoCopier(private val resolver: ContentResolver, private val dir: File) {

    enum class Result { COPIED, EXISTED, MISSING, FAILED }

    init {
        dir.mkdirs()
    }

    fun target(recipeId: String) = File(dir, "$recipeId.jpg")

    /** Copies one photo. A photo already on disk is kept, so a resumed import doesn't redo it. */
    fun copy(recipeId: String, source: Uri?): Result = copyTo(target(recipeId), source, keepExisting = true)

    /** A photo the user picked for a recipe. A fresh file name each time, so image caches show the new one. */
    fun replace(recipeId: String, source: Uri): File? {
        val out = File(dir, "$recipeId-${System.currentTimeMillis()}.jpg")
        return out.takeIf { copyTo(it, source, keepExisting = false) == Result.COPIED }
    }

    private fun copyTo(out: File, source: Uri?, keepExisting: Boolean): Result {
        if (keepExisting && out.exists() && out.length() > 0) return Result.EXISTED
        if (source == null) return Result.MISSING
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(source)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return Result.FAILED
            val longEdge = max(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (longEdge / (sample * 2) >= LONG_EDGE) sample *= 2
            val decoded = resolver.openInputStream(source)!!.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return Result.FAILED
            val rotation = resolver.openInputStream(source)!!.use { ExifInterface(it).rotationDegrees }
            val scaled = scale(decoded, rotation)
            val tmp = File(dir, "${out.name}.tmp")
            tmp.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
            if (!tmp.renameTo(out)) error("rename failed")
            Result.COPIED
        }.getOrElse { Result.FAILED }
    }

    private fun scale(b: Bitmap, rotation: Int): Bitmap {
        val k = LONG_EDGE.toFloat() / max(b.width, b.height)
        if (k >= 1f && rotation == 0) return b
        val m = Matrix().apply {
            if (k < 1f) postScale(k, k)
            if (rotation != 0) postRotate(rotation.toFloat())
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    companion object {
        const val LONG_EDGE = 1080
        const val QUALITY = 85

        /** Shared photos are smaller: a recipe file stays easy to send with a few of them in it. */
        const val SHARE_LONG_EDGE = 800
        const val SHARE_QUALITY = 80

        /** A recipe photo on this phone as a smaller JPEG for a recipe file, or null if it can't be read. */
        fun forSharing(file: File): Pair<ByteArray, String>? = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SHARE_LONG_EDGE) sample *= 2
            val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val k = SHARE_LONG_EDGE.toFloat() / max(decoded.width, decoded.height)
            val scaled = if (k < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * k).toInt(), (decoded.height * k).toInt(), true) else decoded
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, SHARE_QUALITY, out)
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
            out.toByteArray() to "image/jpeg"
        }.getOrNull()

        /**
         * Lists a SAF directory's children as display name → document uri in one
         * query. DocumentFile would issue a query per file, which is slow for
         * 4,600 photos.
         */
        fun listChildren(resolver: ContentResolver, treeUri: Uri, dirDocumentId: String): Map<String, Uri> {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocumentId)
            val out = HashMap<String, Uri>()
            resolver.query(
                children,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    out[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                }
            }
            return out
        }
    }
}
