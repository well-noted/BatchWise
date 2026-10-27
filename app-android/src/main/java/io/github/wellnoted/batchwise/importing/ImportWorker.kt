package io.github.wellnoted.batchwise.importing

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.wellnoted.batchwise.R
import io.github.wellnoted.batchwise.container
import io.github.wellnoted.batchwise.data.AppJson
import io.github.wellnoted.batchwise.data.MatchSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class ImportResult(val import: ImportSummary? = null, val matching: MatchSummary? = null, val error: String? = null, val at: String)

/**
 * Imports another app's export folder in the background, with a foreground
 * notification: recipes, then photos, then ingredient matching. Every recipe
 * is upserted on its own and photos already copied are skipped, so an
 * interrupted import can simply be run again.
 */
class ImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext.container
        val tree = Uri.parse(inputData.getString(KEY_TREE) ?: return@withContext Result.failure())
        val resolver = applicationContext.contentResolver
        runCatching { setForeground(foreground("Starting import", 0, 0)) }

        val outcome = runCatching {
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val root = PhotoCopier.listChildren(resolver, tree, rootId)
            val recipesUri = root["recipes.json"] ?: error("No recipes.json in that folder. Pick the export folder from the other app.")

            // 1. Recipes, streamed.
            val (summary, jobs) = AppExportImport(c.store).run(
                resolver.openInputStream(recipesUri)!!.bufferedReader(Charsets.UTF_8),
                c.store.household(),
            ) { n -> report("Importing recipes", n, 0) }

            // 2. Photos, a few at a time.
            val photosStarted = System.currentTimeMillis()
            val images = root["images"]?.let { dir ->
                PhotoCopier.listChildren(resolver, tree, DocumentsContract.getDocumentId(dir))
            }.orEmpty()
            val copier = PhotoCopier(resolver, c.imagesDir)
            val counts = PhotoCopier.Result.entries.associateWith { AtomicInteger() }
            val done = AtomicInteger()
            coroutineScope {
                jobs.chunked((jobs.size / 4).coerceAtLeast(1)).map { part ->
                    async {
                        part.forEach { job ->
                            val name = job.imageRef.substringAfterLast('/')
                            val result = copier.copy(job.recipeId, images[name])
                            counts.getValue(result).incrementAndGet()
                            if (result == PhotoCopier.Result.COPIED || result == PhotoCopier.Result.EXISTED) {
                                val path = copier.target(job.recipeId).path
                                if (c.store.imagePath(job.recipeId) != path) c.store.setImagePath(job.recipeId, path)
                            }
                            val n = done.incrementAndGet()
                            if (n % 20 == 0) report("Copying photos", n, jobs.size)
                        }
                    }
                }.awaitAll()
            }
            val withPhotos = summary.copy(
                photosCopied = counts.getValue(PhotoCopier.Result.COPIED).get(),
                photosExisting = counts.getValue(PhotoCopier.Result.EXISTED).get(),
                photosMissing = counts.getValue(PhotoCopier.Result.MISSING).get(),
                photosFailed = counts.getValue(PhotoCopier.Result.FAILED).get(),
                photosMillis = System.currentTimeMillis() - photosStarted,
            )
            c.store.setMeta(META_IMPORT, AppJson.encodeToString(ImportSummary.serializer(), withPhotos))

            // 3. Matching, so recipes become portionable.
            val matching = if (c.catalog.hasUsda) c.matching.runFullPass { d, t -> report("Matching ingredients", d, t) } else null
            matching?.let { c.store.setMeta(META_MATCH, AppJson.encodeToString(MatchSummary.serializer(), it)) }
            ImportResult(withPhotos, matching, at = java.time.Instant.now().toString())
        }.getOrElse { ImportResult(error = it.message ?: it::class.simpleName, at = java.time.Instant.now().toString()) }

        c.store.setMeta(META_RESULT, AppJson.encodeToString(ImportResult.serializer(), outcome))
        if (outcome.error == null) Result.success() else Result.failure(workDataOf(KEY_ERROR to outcome.error))
    }

    @Volatile private var lastReport = 0L

    /** Publishes progress to the UI and the notification, at most a few times a second. */
    private fun report(phase: String, done: Int, total: Int) {
        val now = System.currentTimeMillis()
        if (now - lastReport < 250 && done != total) return
        lastReport = now
        setProgressAsync(workDataOf(KEY_PHASE to phase, KEY_DONE to done, KEY_TOTAL to total))
        runCatching { setForegroundAsync(foreground(phase, done, total)) }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground("Importing recipes", 0, 0)

    private fun foreground(phase: String, done: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Imports", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_import)
            .setContentTitle("Importing recipes from another app")
            .setContentText(if (total > 0) "$phase: $done of $total" else if (done > 0) "$phase: $done" else phase)
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
    }

    companion object {
        const val UNIQUE = "app-export-import"
        const val KEY_TREE = "tree"
        const val KEY_PHASE = "phase"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"
        const val META_IMPORT = "last_import"
        const val META_MATCH = "last_match"
        const val META_RESULT = "last_import_result"
        private const val CHANNEL = "imports"
        private const val NOTIFICATION_ID = 41

        fun start(context: Context, tree: Uri) {
            val request = OneTimeWorkRequestBuilder<ImportWorker>().setInputData(workDataOf(KEY_TREE to tree.toString())).build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.KEEP, request)
        }
    }
}

/** Runs only the matching pass, e.g. after the user confirmed many names or on demand. */
class MatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext.container
        val s = c.matching.runFullPass { d, t -> setProgressAsync(workDataOf(ImportWorker.KEY_PHASE to "Matching ingredients", ImportWorker.KEY_DONE to d, ImportWorker.KEY_TOTAL to t)) }
        c.store.setMeta(ImportWorker.META_MATCH, AppJson.encodeToString(MatchSummary.serializer(), s))
        Result.success()
    }

    companion object {
        const val UNIQUE = "match-pass"
        fun start(context: Context) =
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<MatchWorker>().build())
    }
}
