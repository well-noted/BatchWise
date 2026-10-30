package io.github.wellnoted.batchwise.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wellnoted.batchwise.core.kitchen.CookingSession
import io.github.wellnoted.batchwise.core.kitchen.Durations
import io.github.wellnoted.batchwise.core.kitchen.KitchenTimer
import io.github.wellnoted.batchwise.core.kitchen.TimerBoard
import io.github.wellnoted.batchwise.kitchen.KitchenTimers
import kotlinx.coroutines.delay

/*
 * The kitchen tools surface. Timers are the first tool: the timer state and
 * alarm live in kitchen/KitchenTimers.kt and core's TimerBoard; this file is
 * what screens use. Another tool (a unit converter, say) would add its own
 * state beside the timers and its own entry in [KitchenToolsSheet].
 */

/** The cooking session open on screen, if any: timers started meanwhile nest under its notification. */
object CookingFocus {
    @Volatile var key: String? = null
}

/**
 * Keeps this recipe's cooking notification up while Cooking Mode is open, with the current step.
 * On leaving, the notification goes unless timers started here are still running or ringing.
 */
@Composable
fun CookingSessionEffect(recipeIds: List<String>, from: String?, to: String?, titles: List<String>, page: Int, count: Int) {
    val context = LocalContext.current.applicationContext
    val key = remember(recipeIds, from) { CookingSession.keyOf(recipeIds, from) }
    DisposableEffect(key) {
        CookingFocus.key = key
        KitchenTimers.beginSession(context, CookingSession(key, recipeIds, from, to, titles.joinToString(", "), page, count))
        onDispose {
            if (CookingFocus.key == key) CookingFocus.key = null
            KitchenTimers.leaveSession(context, key)
        }
    }
    LaunchedEffect(key, page, count) { KitchenTimers.sessionStep(context, key, page, count) }
}

/** Starts a timer for (recipe title, step text, seconds). Asks for notifications the first time, in context, and says so if they're off. */
@Composable
fun rememberTimerStarter(): (String, String, Int) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<Triple<String, String, Int>?>(null) }
    fun begin(t: Triple<String, String, Int>, notifyOk: Boolean) {
        KitchenTimers.start(context, t.first, t.second, t.third, CookingFocus.key)
        // Told once that notifications are off; after that the timer just starts, and the timers list still says so.
        val warn = !notifyOk && KitchenTimers.shouldWarnNotificationsOff(context)
        val msg = if (warn) "Timer started, but notifications are off, so it can't ring when the app is closed. Turn them on in Settings."
        else "Timer started: ${Durations.label(t.third)}"
        Toast.makeText(context, msg, if (warn) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pending?.let { begin(it, granted) }
        pending = null
    }
    return { label, detail, seconds ->
        val t = Triple(label, detail, seconds)
        val needsAsk = Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needsAsk) { pending = t; ask.launch(Manifest.permission.POST_NOTIFICATIONS) } else begin(t, KitchenTimers.canNotify(context))
    }
}

/**
 * A step's text with a small timer button right after each time it names
 * ("Cook for 35 minutes ⏱"). A range such as "10 to 12 minutes" starts the
 * shorter time. [label] is the recipe's title, shown with the timer.
 */
@Composable
fun StepText(
    text: String,
    label: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    color: Color = Color.Unspecified,
    decoration: TextDecoration? = null,
) {
    val start = rememberTimerStarter()
    val spans = remember(text) { Durations.find(text) }
    if (spans.isEmpty()) {
        Text(text, modifier, style = style, color = color, textDecoration = decoration)
        return
    }
    val size = if (style.fontSize.isSpecified) style.fontSize else 16.sp
    val annotated = remember(text, spans) {
        buildAnnotatedString {
            var at = 0
            spans.forEachIndexed { i, s ->
                append(text.substring(at, s.end))
                append(" ")
                appendInlineContent("timer$i", "timer")
                at = s.end
            }
            append(text.substring(at))
        }
    }
    val inline = spans.mapIndexed { i, s ->
        "timer$i" to InlineTextContent(Placeholder(size * 1.6, size * 1.5, PlaceholderVerticalAlign.TextCenter)) {
            Box(
                Modifier.fillMaxSize().padding(1.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer)
                    .clickable(onClickLabel = "Start a ${Durations.label(s.seconds)} timer") { start(label, text, s.seconds) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Timer, "Start a ${Durations.label(s.seconds)} timer" + if (s.isRange) " (the shorter time)" else "", Modifier.size(size.value.dp * 1.1f), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }.toMap()
    Text(annotated, modifier, style = style, color = color, textDecoration = decoration, inlineContent = inline)
}

private val androidx.compose.ui.unit.TextUnit.isSpecified get() = this != androidx.compose.ui.unit.TextUnit.Unspecified

/** The clock that ticks once a second while any timer is listed. */
@Composable
private fun rememberNow(running: Boolean) = produceState(System.currentTimeMillis(), running) {
    while (running) { value = System.currentTimeMillis(); delay(1000) }
}

/**
 * A strip across the top of every screen while a timer is running: the next
 * one to finish, how many more there are, and a tap opens the list.
 */
@Composable
fun RunningTimersStrip() {
    val context = LocalContext.current
    val board by KitchenTimers.board(context).collectAsState()
    var open by remember { mutableStateOf(false) }
    // A tap on a timer notification brings the app back where it was and shows the list.
    val tapped by FocusBus.openTimers.collectAsState()
    LaunchedEffect(tapped) { if (tapped) { FocusBus.openTimers.value = false; open = true } }
    // Catches timers that ran out while the app was in the background and the alarm hasn't been handled.
    LaunchedEffect(board.timers.size) { KitchenTimers.fireDue(context) }
    if (board.timers.isEmpty()) { open = false; return }
    val now by rememberNow(true)
    val first = board.ordered(now).first()
    val ringing = first.isRinging(now)
    Surface(
        Modifier.fillMaxWidth().clickable { open = true },
        color = if (ringing) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Timer, null)
            Text(
                (if (ringing) "Done: " else "") + first.label + (if (ringing) "" else " " + TimerBoard.clock(first.remainingMs(now))) +
                    if (board.timers.size > 1) " · +${board.timers.size - 1} more" else "",
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1,
            )
            Text("Timers", style = MaterialTheme.typography.labelMedium)
        }
    }
    if (open) KitchenToolsSheet(onDismiss = { open = false })
}

/** Everything in the kitchen tools: the running timers, each with its recipe and step, and a Stop and Add 5 minutes for each. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KitchenToolsSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val board by KitchenTimers.board(context).collectAsState()
    val now by rememberNow(true)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Timers", style = MaterialTheme.typography.titleLarge)
            if (!KitchenTimers.canNotify(context)) {
                Text("Notifications are off, so timers can't ring when the app is closed.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Turn on notifications") }
            }
            if (board.timers.isEmpty()) Text("No timers running. Tap the timer button beside a time in a step to start one.", style = MaterialTheme.typography.bodyMedium)
            board.ordered(now).forEach { t -> TimerRow(t, now) }
        }
    }
}

@Composable
private fun TimerRow(t: KitchenTimer, now: Long) {
    val context = LocalContext.current
    val ringing = t.isRinging(now)
    Surface(shape = MaterialTheme.shapes.medium, color = if (ringing) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(t.label, style = MaterialTheme.typography.titleSmall)
                    Text(t.detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(if (ringing) "Done" else TimerBoard.clock(t.remainingMs(now)), style = MaterialTheme.typography.headlineSmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ KitchenTimers.addTime(context, t.id) }, Modifier.weight(1f)) { Text("+5 min") }
                OutlinedButton({ KitchenTimers.stop(context, t.id) }, Modifier.weight(1f)) { Text(if (ringing) "Stop" else "Cancel") }
            }
        }
    }
}
