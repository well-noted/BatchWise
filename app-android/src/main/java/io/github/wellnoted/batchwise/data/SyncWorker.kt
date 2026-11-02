package io.github.wellnoted.batchwise.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.wellnoted.batchwise.container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Runs one sync with the configured server. Does nothing when sync isn't set up. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = applicationContext.container.store
        val client = SyncClient.configured(store) ?: return@withContext Result.success()
        val report = runCatching { client.sync(photoBudgetMs = SyncClient.WORKER_DOWNLOAD_BUDGET_MS) }.getOrElse {
            SyncReport(java.time.Instant.now().toString(), error = it.message ?: it::class.simpleName)
        }
        store.setMeta(SyncClient.META_REPORT, AppJson.encodeToString(SyncReport.serializer(), report))
        // Up to date with the household now: avatars picked on this phone in earlier builds can go on their people.
        if (report.error == null) runCatching { store.migrateLocalAvatars() }
        // Photos still to come (a big library takes several runs): come back for them.
        if (report.error == null && SyncClient.photosLeft(store) > 0 && runAttemptCount < 5) soon(applicationContext, 60)
        // Network trouble is retried with backoff. Anything else (a bad token, say) waits for the user.
        if (report.error != null && runAttemptCount < 5 && (report.error.contains("HTTP 5") || !report.error.startsWith("HTTP"))) Result.retry()
        else Result.success()
    }

    companion object {
        private const val SOON = "sync-soon"
        private const val PERIODIC = "sync-periodic"
        private val NETWORK = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /**
         * Syncs shortly. Edits arrive in bursts (an import commits hundreds of
         * batches), so a pending request is kept rather than replaced, and the
         * sync itself loops until the outbox is empty.
         */
        fun soon(context: Context, delaySeconds: Long = 10) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(NETWORK).setInitialDelay(delaySeconds, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP, request)
        }

        /**
         * Syncs straight away. Replaces a waiting delayed or backed-off sync rather than
         * keeping it, which made the button do nothing. The button is disabled while one runs.
         */
        fun now(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(NETWORK).build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, request)
        }

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(30, TimeUnit.MINUTES).setConstraints(NETWORK).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        const val UNIQUE_NOW = SOON
    }
}
