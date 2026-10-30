package io.github.wellnoted.batchwise.kitchen

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.wellnoted.batchwise.MainActivity
import io.github.wellnoted.batchwise.core.kitchen.KitchenTimer
import io.github.wellnoted.batchwise.core.kitchen.TimerBoard
import io.github.wellnoted.batchwise.core.kitchen.TimerNotifications
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * The phone side of the kitchen timers: one shared [TimerBoard] that the
 * recipe screen, prep session and Cooking Mode all start timers on and read.
 *
 * The logic (what's running, what's due, what's next) is [TimerBoard] in core,
 * and what the shade should show is [TimerNotifications]. This only saves it,
 * schedules the next alarm, and posts the notifications.
 *
 * The alarm is [AlarmManager.setAlarmClock]: exact, allowed through Doze and
 * app standby, and it needs no exact-alarm permission. It's what clock apps
 * use. It lasts until a reboot, so [TimerReceiver] schedules it again on boot.
 * The only permission asked for is notifications (Android 13+).
 *
 * A running timer also has an ongoing notification whose countdown the system
 * draws itself (a chronometer), so nothing updates it each second and no
 * foreground service is needed: it is posted when the timer starts or changes,
 * and the alarm swaps it for the alert when time is up. Every change to the
 * board goes through [change], so a timer that arrives some other way gets the
 * same notifications.
 */
object KitchenTimers {
    private const val PREFS = "kitchen_timers"
    private const val KEY = "board"
    private const val KEY_WARNED = "warned_notifications_off"

    /** The alert when a timer runs out: loud, heads-up. The id is kept from before so a sound the user chose stays. */
    const val CHANNEL = "kitchen_timers_v1"

    /** The countdown while a timer runs: quiet. */
    const val RUNNING_CHANNEL = "kitchen_timers_running_v1"
    private const val GROUP = "kitchen_timers"
    private const val TAG = "kitchen_timer"
    private const val SUMMARY_ID = 1
    const val ADD_MS = 5 * 60_000L
    const val ADD_ONE_MS = 60_000L

    private val state = MutableStateFlow<TimerBoard?>(null)

    /** The timers running now, for the UI to collect. Loaded from storage on first use. */
    fun board(context: Context): StateFlow<TimerBoard> {
        if (state.value == null) synchronized(this) { if (state.value == null) state.value = load(context) }
        @Suppress("UNCHECKED_CAST")
        return state as StateFlow<TimerBoard>
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun load(c: Context) = TimerBoard.fromJson(prefs(c).getString(KEY, null))

    @Synchronized
    private fun change(context: Context, f: (TimerBoard) -> TimerBoard): TimerBoard {
        val old = state.value ?: load(context)
        val new = f(old)
        prefs(context).edit().putString(KEY, new.toJson()).apply()
        state.value = new
        schedule(context, new)
        syncNotifications(context, new)
        return new
    }

    fun start(context: Context, label: String, detail: String, seconds: Int): String {
        val id = UUID.randomUUID().toString()
        change(context) { it.start(id, label, detail, seconds * 1000L, System.currentTimeMillis()) }
        return id
    }

    fun addTime(context: Context, id: String, ms: Long = ADD_MS) {
        cancelNotification(context, id)
        change(context) { it.addTime(id, ms, System.currentTimeMillis()) }
    }

    fun stop(context: Context, id: String) {
        cancelNotification(context, id)
        change(context) { it.stop(id) }
    }

    /** Announces every timer that has run out, and arms the alarm for the next one. Called by the alarm, on boot and when the app opens. */
    fun fireDue(context: Context) {
        val now = System.currentTimeMillis()
        val due = (state.value ?: load(context)).due(now)
        due.forEach { notify(context, it.id, it.label, it.detail) }
        change(context) { b -> due.fold(b) { acc, t -> acc.markNotified(t.id) } }
    }

    /** Re-arms the alarm for what's saved, and puts the notifications back, after a reboot or an update. */
    fun restore(context: Context) {
        state.value = load(context)
        fireDue(context)
    }

    private fun schedule(context: Context, board: TimerBoard) {
        val am = context.getSystemService(AlarmManager::class.java)
        val fire = pending(context, TimerReceiver.ACTION_ALARM, null, PendingIntent.FLAG_UPDATE_CURRENT)
        val at = board.nextAlarmAtMs
        if (at == null) { am.cancel(fire); return }
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // An exact alarm needs a permission the system can refuse or the user can revoke; a timer that rings a little late is better than a crash.
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, open), fire)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire)
        }
    }

    private fun pending(context: Context, action: String, id: String?, flags: Int, addMs: Long = 0): PendingIntent {
        val i = Intent(context, TimerReceiver::class.java).setAction(action).also {
            if (id != null) it.putExtra(TimerReceiver.EXTRA_ID, id)
            if (addMs > 0) it.putExtra(TimerReceiver.EXTRA_MS, addMs)
        }
        // One request code per timer and amount, so each timer's Cancel, +1 and +5 are separate intents (extras don't tell PendingIntents apart).
        return PendingIntent.getBroadcast(context, (id?.hashCode() ?: 0) * 31 + addMs.toInt(), i, flags or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun cancelNotification(context: Context, id: String) = context.getSystemService(NotificationManager::class.java).cancel(TAG, id.hashCode())

    /** Tapping a timer notification brings the app back as it was (Cooking Mode included) and shows the timer list. */
    private fun openTimers(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 1,
        Intent(context, MainActivity::class.java).setAction(MainActivity.OPEN_TIMERS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Makes the shade match [board]: an ongoing countdown for each running timer, a header when there are
     * several, and nothing left over for a timer that was stopped here or on another device.
     */
    private fun syncNotifications(context: Context, board: TimerBoard) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val plan = TimerNotifications.plan(board, System.currentTimeMillis())
        val keep = plan.keepIds.map { it.hashCode() }.toSet()
        nm.activeNotifications.filter { it.tag == TAG && it.id != SUMMARY_ID && it.id !in keep }.forEach { nm.cancel(TAG, it.id) }
        if (plan.summary == null) nm.cancel(TAG, SUMMARY_ID)
        if (!canNotify(context)) return
        ensureChannels(context)
        plan.running.forEach { r ->
            val n = NotificationCompat.Builder(context, RUNNING_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(r.title)
                .setContentText(r.text)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setWhen(r.endsAtMs)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setGroup(GROUP)
                .setContentIntent(openTimers(context))
                .addAction(0, "Cancel", pending(context, TimerReceiver.ACTION_STOP, r.timerId, PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(0, "+1 min", pending(context, TimerReceiver.ACTION_ADD, r.timerId, PendingIntent.FLAG_UPDATE_CURRENT, ADD_ONE_MS))
                .addAction(0, "+5 min", pending(context, TimerReceiver.ACTION_ADD, r.timerId, PendingIntent.FLAG_UPDATE_CURRENT, ADD_MS))
                .build()
            nm.notify(TAG, r.timerId.hashCode(), n)
        }
        plan.summary?.let { s ->
            val n = NotificationCompat.Builder(context, RUNNING_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(s.title)
                .setContentText(s.text)
                .setGroup(GROUP)
                .setGroupSummary(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openTimers(context))
                .build()
            nm.notify(TAG, SUMMARY_ID, n)
        }
    }

    /** Whether to tell the user, once, that notifications are off. Later starts stay quiet; the timer list keeps saying so. */
    fun shouldWarnNotificationsOff(context: Context): Boolean {
        val p = prefs(context)
        if (p.getBoolean(KEY_WARNED, false)) return false
        p.edit().putBoolean(KEY_WARNED, true).apply()
        return true
    }

    private fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(RUNNING_CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(RUNNING_CHANNEL, "Running timers", NotificationManager.IMPORTANCE_LOW).apply {
                description = "A countdown in the notification shade while a cooking timer runs."
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            })
        }
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val channel = NotificationChannel(CHANNEL, "Finished timers", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Rings when a cooking timer runs out, even with the screen off."
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 600)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            setBypassDnd(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun notify(context: Context, id: String, label: String, detail: String) {
        if (!canNotify(context)) return
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(TimerNotifications.doneTitle(KitchenTimer(id, label, detail, 0, 0)))
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openTimers(context))
            .setOnlyAlertOnce(false)
            .setGroup(GROUP)
            // Swiping it away is the same as Dismiss: the finished timer goes from the list too.
            .setDeleteIntent(pending(context, TimerReceiver.ACTION_STOP, id, PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(0, "Dismiss", pending(context, TimerReceiver.ACTION_STOP, id, PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(0, "+1 min", pending(context, TimerReceiver.ACTION_ADD, id, PendingIntent.FLAG_UPDATE_CURRENT, ADD_ONE_MS))
            .build()
        // Keep ringing and buzzing until it's dealt with, not once. It stays in the shade until dismissed.
        n.flags = n.flags or android.app.Notification.FLAG_INSISTENT
        nm.notify(TAG, id.hashCode(), n)
    }

    /** True when alerts can be shown: below Android 13 always, above it only once notifications are allowed. */
    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) &&
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
}

/** The alarm going off, the notification's Cancel/Dismiss and +1/+5 minutes, and the phone starting up. */
class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID)
        when (intent.action) {
            ACTION_STOP -> id?.let { KitchenTimers.stop(context, it) }
            ACTION_ADD -> id?.let { KitchenTimers.addTime(context, it, intent.getLongExtra(EXTRA_MS, KitchenTimers.ADD_MS)) }
            ACTION_ALARM -> KitchenTimers.fireDue(context)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> KitchenTimers.restore(context)
        }
    }

    companion object {
        const val ACTION_ALARM = "io.github.wellnoted.batchwise.TIMER_ALARM"
        const val ACTION_STOP = "io.github.wellnoted.batchwise.TIMER_STOP"
        const val ACTION_ADD = "io.github.wellnoted.batchwise.TIMER_ADD"
        const val EXTRA_ID = "timer_id"
        const val EXTRA_MS = "add_ms"
    }
}
