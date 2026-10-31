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
 * The daily reminders, run hourly:
 * - **Take out tonight:** from [FROM_HOUR], when something has to come out of the freezer tonight.
 * - **Needs attention:** from [BATCH_FROM_HOUR], when a ferment or starter is due a taste, a feed or a move.
 *
 * Each notifies once a day, and again that day only when its list grows.
 */
class ThawWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return@withContext Result.success()
        val c = applicationContext.container
        val today = LocalDate.now()
        val hour = LocalTime.now().hour
        if (hour in FROM_HOUR until UNTIL_HOUR) runCatching {
            val steps = Thaw.tonight(Thaw.load(c.store, c.catalog, today.toString(), today.plusDays(7).toString()), today.toString())
            val names = steps.map { it.name + if (it.amount != "all of it") " (${it.amount})" else "" }
            remind(c.store, META_TOLD, today.toString(), steps.map { it.itemId }) {
                notify(THAW_CHANNEL, "Thawing", NOTIFICATION_ID, "Take out tonight", names.joinToString(), "Move to the fridge so it's thawed in time: ${names.joinToString()}")
            }
        }
        if (hour in BATCH_FROM_HOUR until UNTIL_HOUR) runCatching {
            val due = Batches.attention(c.store, today.toString())
            val lines = due.map { s -> s.name + ": " + (s.next?.action?.replaceFirstChar { it.lowercase() } ?: "past its longest time") }
            remind(c.store, META_BATCHES_TOLD, today.toString(), due.map { it.itemId }) {
                notify(BATCH_CHANNEL, "Ferments and starters", BATCH_NOTIFICATION_ID, "Needs attention", due.joinToString { it.name }, lines.joinToString("\n"))
            }
        }
        if (hour in BATCH_FROM_HOUR until UNTIL_HOUR) runCatching {
            // Prep to start today or overdue (soaking beans for a meal): the same panel, the same permission and the same channel as ferments.
            val due = PrepWarnings.items(c.store, c.catalog).filter { it.startBy.take(10) <= today.toString() }
            val lines = due.map { p -> (if (p.soak) "Soak " else "Cook ") + p.beanLabel + " for " + p.forRecipeTitle + ", by " + p.startBy.takeLast(5) }
            remind(c.store, META_PREP_TOLD, today.toString(), due.map { "${it.beanType}:${it.mealDate}:${it.occasionId}" }) {
                notify(BATCH_CHANNEL, "Ferments and starters", PREP_NOTIFICATION_ID, "Start this today", due.joinToString { it.beanLabel }, lines.joinToString("\n"))
            }
        }
        Result.success()
    }

    private fun notify(channel: String, channelName: String, id: Int, title: String, text: String, long: String) {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(channel) == null) {
            nm.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).setAction(MainActivity.OPEN_INBOX)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(R.drawable.ic_stat_thaw)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(long))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(id, n)
    }

    companion object {
        private const val UNIQUE = "thaw-reminder"
        private const val THAW_CHANNEL = "thawing"
        private const val BATCH_CHANNEL = "batches"
        private const val NOTIFICATION_ID = 2
        private const val BATCH_NOTIFICATION_ID = 3
        private const val PREP_NOTIFICATION_ID = 4
        private const val META_PREP_TOLD = "prep_told"
        private const val BATCH_FROM_HOUR = 9
        private const val META_BATCHES_TOLD = "batches_told"
        private const val FROM_HOUR = 16
        private const val UNTIL_HOUR = 22
        private const val META_TOLD = "thaw_told"

        /**
         * Calls [notify] when [ids] has something not yet told today (by [metaKey]), and records it.
         * Nothing to tell, or nothing new since the last notice today, does nothing.
         */
        fun remind(store: Store, metaKey: String, today: String, ids: List<String>, notify: () -> Unit): Boolean {
            if (ids.isEmpty()) return false
            val told = store.meta(metaKey)?.split('|')
            val key = ids.distinct().sorted()
            if (told?.firstOrNull() == today && told.drop(1).containsAll(key)) return false
            notify()
            store.setMeta(metaKey, (listOf(today) + key).joinToString("|"))
            return true
        }

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ThawWorker>(1, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(UNIQUE, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
