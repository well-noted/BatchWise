package io.github.wellnoted.batchwise.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import io.github.wellnoted.batchwise.agent.AgentMode
import io.github.wellnoted.batchwise.agent.ChatItem
import io.github.wellnoted.batchwise.agent.OnScreen
import io.github.wellnoted.batchwise.ui.theme.Motion
import io.github.wellnoted.batchwise.voice.HoldEffect
import io.github.wellnoted.batchwise.voice.HoldEvent
import io.github.wellnoted.batchwise.voice.HoldPhase
import io.github.wellnoted.batchwise.voice.HoldState
import io.github.wellnoted.batchwise.voice.HoldToTalk
import io.github.wellnoted.batchwise.voice.VoiceFactory
import io.github.wellnoted.batchwise.voice.VoicePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Notice(val text: String, val openSettings: Boolean = false)

/**
 * The mic on a recipe or prep session. Press and hold to talk, let go to send, slide away to
 * cancel; the reply arrives in a card above the button while the rest of the screen stays
 * usable. With "Use the old tap-to-open voice sheet" on, a tap opens [onOpenSheet] instead.
 * Screen-reader users, who can't hold, always get the sheet by double-tapping.
 *
 * [onScreen] is read when a message is sent, so it describes the screen at that moment.
 */
@Composable
fun SpeakButton(
    onScreen: () -> OnScreen,
    onOpenSheet: () -> Unit,
    /** Buttons for recipes saved in the turn, e.g. "Show Pepper". Null hides them. */
    savedAction: ((id: String, title: String) -> Pair<String, () -> Unit>?)? = null,
    onTurnDone: (saved: List<String>) -> Unit = {},
) {
    val c = appContainer()
    val context = LocalContext.current
    val agent = c.agent
    val prefs by rememberQuery { VoicePrefs.load(store) }
    val oldSheet = prefs?.oldSheet == true
    val server = rememberQuery { agent.settings.mode }.value == AgentMode.SERVER

    var hold by remember { mutableStateOf(HoldState()) }
    var notice by remember { mutableStateOf<Notice?>(null) }
    var noticeId by remember { mutableStateOf(0) }
    /** Where this turn's items start in the chat, once sent; null when no reply card is showing. */
    var turnStart by remember { mutableStateOf<Int?>(null) }
    var saved by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val busy by agent.busy.collectAsState()
    val items by agent.items.collectAsState()

    val selection = remember { VoiceFactory.selection(c.store, agent.settings) }
    val tts = remember { VoiceFactory.speechOutput(context, selection) }
    var dispatch: (HoldEvent) -> Unit = {}
    val speech = remember { VoiceFactory.speechToText(context, selection) { dispatch(HoldEvent.Heard(it)) } }

    fun tell(n: Notice) { notice = n; noticeId++ }

    fun send(text: String) {
        if (agent.busy.value) { tell(Notice("The assistant is still answering a message. Try again in a moment.")); return }
        notice = null
        val screen = onScreen()
        val start = agent.items.value.size
        turnStart = start
        saved = emptyList()
        c.background.launch {
            val ids = agent.send(text, emptyList(), emptyList(), screen)
            val titles = ids.distinct().mapNotNull { id -> c.store.recipe(id)?.let { id to it.title } }
            val reply = agent.items.value.drop(start).filterIsInstance<ChatItem.Assistant>().joinToString("\n") { it.text }
            val readAloud = agent.settings.voiceReadAloud
            withContext(Dispatchers.Main) {
                saved = titles
                onTurnDone(ids)
                if (readAloud) tts.speak(ChatMarkdown.render(reply).text)
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val canAskAgain = ok || context.findActivity()?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true
        dispatch(HoldEvent.PermissionResult(ok, canAskAgain))
    }

    dispatch = { event ->
        val step = HoldToTalk.reduce(hold, event)
        hold = step.state
        step.effects.forEach { effect ->
            when (effect) {
                HoldEffect.RequestPermission -> permission.launch(Manifest.permission.RECORD_AUDIO)
                HoldEffect.StartListening -> { tts.stop(); speech.start() }
                HoldEffect.StopListening -> speech.stop()
                HoldEffect.CancelListening -> speech.cancel()
                is HoldEffect.Send -> send(effect.text)
                is HoldEffect.Problem -> tell(Notice(effect.message, effect.openSettings))
                is HoldEffect.Hint -> tell(Notice(effect.message))
            }
        }
    }

    // The recognizer's own failures and its empty results come through as a problem.
    LaunchedEffect(speech.problem) { speech.problem?.let { dispatch(HoldEvent.Failed(it)) } }
    // Released, but no answer from the recognizer: use what there is.
    LaunchedEffect(hold.phase) {
        if (hold.phase == HoldPhase.FINISHING) { delay(HoldToTalk.FINISH_TIMEOUT_MILLIS); dispatch(HoldEvent.TimedOut) }
    }
    LaunchedEffect(noticeId) { if (notice != null) { delay(7_000); notice = null } }

    val lifecycle = context.findActivity() as? LifecycleOwner
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) dispatch(HoldEvent.Interrupted) }
        lifecycle?.lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.lifecycle?.removeObserver(observer)
            speech.release(); tts.shutdown()
        }
    }

    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        turnStart?.let { from ->
            ReplyCard(
                items.drop(from), busy, server,
                saved.mapNotNull { (id, title) -> if (busy) null else savedAction?.invoke(id, title) },
                onDone = { turnStart = null },
                ask = ::send,
            )
        }
        notice?.let { n ->
            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.widthIn(max = 300.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(n.text, style = MaterialTheme.typography.bodyMedium)
                    if (n.openSettings) TextButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                    }) { Text("Allow in Settings") }
                }
            }
        }
        if (hold.phase == HoldPhase.LISTENING || hold.phase == HoldPhase.FINISHING) {
            val words = listOf(hold.pending, speech.heard).filter { it.isNotBlank() }.joinToString(" ")
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), shadowElevation = 2.dp, modifier = Modifier.widthIn(max = 300.dp)) {
                Text(
                    when {
                        hold.phase == HoldPhase.FINISHING -> "Sending…"
                        hold.willCancel -> "Let go to cancel"
                        words.isEmpty() -> "Listening… slide away to cancel"
                        else -> words.takeLast(140)
                    },
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        MicButton(
            listening = hold.phase == HoldPhase.LISTENING, cancelling = hold.willCancel,
            level = { speech.level }, oldSheet = oldSheet,
            hasPermission = { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
            dispatch = { dispatch(it) }, onTap = onOpenSheet,
        )
    }
}

private fun Context.findActivity(): Activity? {
    var c = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

private suspend fun AwaitPointerEventScope.nextChange(id: PointerId) = awaitPointerEvent().changes.firstOrNull { it.id == id }

/** A 48dp mic: the whole circle is the touch target, with a halo that glows and pulses while listening. */
@Composable
private fun MicButton(
    listening: Boolean, cancelling: Boolean, level: () -> Float, oldSheet: Boolean,
    hasPermission: () -> Boolean, dispatch: (HoldEvent) -> Unit, onTap: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val cancelDistance = with(LocalDensity.current) { 96.dp.toPx() }
    Box(contentAlignment = Alignment.Center) {
        if (listening) PulseHalo(if (cancelling) colors.error else colors.primary, level)
        Surface(
            shape = CircleShape,
            color = when { cancelling -> colors.error; listening -> colors.primary; else -> colors.primaryContainer },
            contentColor = when { cancelling -> colors.onError; listening -> colors.onPrimary; else -> colors.onPrimaryContainer },
            shadowElevation = if (listening) 6.dp else 3.dp,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    contentDescription = if (oldSheet) "Speak to the assistant" else "Hold to talk to the assistant"
                    role = Role.Button
                    // Holding isn't possible with a screen reader, so a double tap opens the sheet.
                    onClick(label = "Open the voice sheet") { onTap(); true }
                }
                .pointerInput(oldSheet) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (oldSheet) {
                            // A plain tap: open the sheet on lift, unless the finger wandered off.
                            while (true) {
                                val ch = nextChange(down.id) ?: return@awaitEachGesture
                                if (!ch.pressed) { onTap(); return@awaitEachGesture }
                                if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop * 3) return@awaitEachGesture
                            }
                        }
                        var released = false
                        try {
                            dispatch(HoldEvent.Press(hasPermission()))
                            var away = false
                            while (true) {
                                val ch = nextChange(down.id) ?: break
                                if (!ch.pressed) { released = true; dispatch(HoldEvent.Release(ch.uptimeMillis - down.uptimeMillis)); break }
                                val nowAway = (ch.position - down.position).getDistance() > cancelDistance
                                if (nowAway != away) { away = nowAway; dispatch(HoldEvent.Drag(away)) }
                                ch.consume()
                            }
                        } finally {
                            // The system took the touch away (a permission prompt, a call): treat it as letting go.
                            if (!released) dispatch(HoldEvent.Interrupted)
                        }
                    }
                },
        ) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(if (cancelling) Icons.Outlined.Close else Icons.Outlined.Mic, null, Modifier.size(24.dp))
            }
        }
    }
}

/** Soft rings round the mic. Reduced motion keeps them still, at a fixed glow. */
@Composable
private fun PulseHalo(color: Color, level: () -> Float) {
    val reduced = Motion.reduced
    val pulse: State<Float> = if (reduced) remember { mutableStateOf(0.5f) } else rememberInfiniteTransition(label = "listening").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse",
    )
    Box(
        Modifier.size(48.dp).drawBehind {
            val r = size.minDimension / 2
            val grow = r * (0.3f + 0.3f * pulse.value + (if (reduced) 0f else 0.4f * level()))
            drawCircle(color.copy(alpha = 0.18f), r + grow)
            drawCircle(color.copy(alpha = 0.32f), r + grow * 0.5f)
        },
    )
}

/** The agent's answer to a held message: shown over the screen but not blocking it. */
@Composable
private fun ReplyCard(
    items: List<ChatItem>, busy: Boolean, server: Boolean,
    actions: List<Pair<String, () -> Unit>>, onDone: () -> Unit, ask: (String) -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(20.dp), shadowElevation = 6.dp, modifier = Modifier.widthIn(max = 340.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) { TurnResult(items, busy, server, ask) }
            actions.forEach { (label, go) -> Button(onClick = { onDone(); go() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) } }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = onDone, Modifier.heightIn(min = 48.dp)) { Text(if (busy) "Hide" else "Done") }
            }
        }
    }
}
