package io.github.wellnoted.batchwise.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.wellnoted.batchwise.MainActivity
import io.github.wellnoted.batchwise.R
import io.github.wellnoted.batchwise.container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/**
 * The evening reminder: from [FROM_HOUR], once a day, a notification when
 * something has to come out of the freezer tonight. Runs hourly; it only
 * notifies again the same evening when the list grows.
 */
class ThawWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (LocalTime.now().hour !in FROM_HOUR until UNTIL_HOUR) return@withContext Result.success()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return@withContext Result.success()
        val c = applicationContext.container
        val today = LocalDate.now()
        val steps = runCatching { Thaw.tonight(Thaw.load(c.store, c.catalog, today.toString(), today.plusDays(7).toString()), today.toString()) }
            .getOrElse { return@withContext Result.success() }
        val told = c.store.meta(META_TOLD)?.split('|')
        val key = steps.map { it.itemId }.sorted()
        val already = told?.firstOrNull() == today.toString() && told.drop(1).containsAll(key)
        if (steps.isEmpty() || already) return@withContext Result.success()
        notify(steps.map { it.name + if (it.amount != "all of it") " (${it.amount})" else "" })
        c.store.setMeta(META_TOLD, (listOf(today.toString()) + key).joinToString("|"))
        Result.success()
    }

    private fun notify(names: List<String>) {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Thawing", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = names.joinToString()
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_thaw)
            .setContentTitle("Take out tonight")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("Move to the fridge so it's thawed in time: $text"))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID, n)
    }

    companion object {
        private const val UNIQUE = "thaw-reminder"
        private const val CHANNEL = "thawing"
        private const val NOTIFICATION_ID = 2
        private const val FROM_HOUR = 16
        private const val UNTIL_HOUR = 22
        private const val META_TOLD = "thaw_told"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ThawWorker>(1, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(UNIQUE, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
