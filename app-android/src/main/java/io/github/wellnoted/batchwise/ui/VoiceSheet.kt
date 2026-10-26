package io.github.wellnoted.batchwise.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.wellnoted.batchwise.agent.AgentMode
import io.github.wellnoted.batchwise.agent.ChatItem
import io.github.wellnoted.batchwise.agent.OnScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The big mic on a recipe or prep session: easy to hit with a knuckle. */
@Composable
fun SpeakButton(onClick: () -> Unit) {
    LargeFloatingActionButton(onClick, Modifier.semantics { contentDescription = "Speak to the assistant" }) {
        Icon(Icons.Outlined.Mic, null, Modifier.size(36.dp))
    }
}

/**
 * Speak to the assistant about what's on screen, hands busy: it starts listening at once,
 * shows the words as they're heard (editable), sends when the person stops talking, and shows
 * the reply and what changed here, each change with Undo. [onSaved] gets the recipes saved
 * in the turn, for "Show the Pepper version"; [onOpenChat] continues in the full chat.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSheet(
    onScreen: OnScreen,
    onDismiss: () -> Unit,
    onOpenChat: () -> Unit,
    /** Buttons for recipes saved in the turn, e.g. "Show Pepper" on the recipe screen. Null hides them. */
    savedAction: ((id: String, title: String) -> Pair<String, () -> Unit>?)? = null,
    onTurnDone: (saved: List<String>) -> Unit = {},
) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val agent = c.agent
    val busy by agent.busy.collectAsState()
    val items by agent.items.collectAsState()
    var text by remember { mutableStateOf("") }
    /** Where this turn's items start in the chat, once sent. */
    var start by remember { mutableStateOf<Int?>(null) }
    var saved by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var countdown by remember { mutableIntStateOf(0) }
    var edited by remember { mutableStateOf(false) }
    val settings by rememberQuery { agent.settings.voiceAutoSend to agent.settings.voiceReadAloud }
    val mode by rememberQuery { agent.settings.mode }

    val tts = remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) { onDispose { tts.value?.shutdown() } }

    fun send() {
        val msg = text.trim()
        if (msg.isEmpty() || busy) return
        countdown = 0
        start = agent.items.value.size
        saved = emptyList()
        scope.launch {
            val ids = withContext(Dispatchers.IO) { agent.send(msg, emptyList(), emptyList(), onScreen) }
            saved = withContext(Dispatchers.IO) { ids.distinct().mapNotNull { id -> c.store.recipe(id)?.let { id to it.title } } }
            onTurnDone(ids)
            if (settings?.second == true) {
                val reply = agent.items.value.drop(start ?: 0).filterIsInstance<ChatItem.Assistant>().joinToString("\n") { it.text }
                speak(context, tts, ChatMarkdown.render(reply).text)
            }
        }
    }

    val speech = remember {
        SpeechInput(context) { heardText ->
            text = heardText
            edited = false
        }
    }
    DisposableEffect(Unit) { onDispose { speech.release() } }
    // Words as they're heard fill the box; typing takes over.
    LaunchedEffect(speech.heard) { if (speech.listening && speech.heard.isNotBlank()) text = speech.heard }
    // Sent on a pause: a short countdown the person can stop by touching the words.
    LaunchedEffect(speech.listening, text) {
        if (!speech.listening && !edited && text.isNotBlank() && start == null && settings?.first == true && speech.problem == null) {
            countdown = 2
            while (countdown > 0) { delay(1_000); if (countdown == 0) return@LaunchedEffect; countdown-- }
            if (!edited) send()
        }
    }

    var permissionProblem by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        permissionProblem = !ok
        if (ok) speech.start()
    }
    fun listen() {
        start = null; text = ""; edited = false; countdown = 0
        tts.value?.stop()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) speech.start()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    LaunchedEffect(Unit) { if (!busy) listen() }

    ModalBottomSheet(onDismissRequest = { speech.cancel(); onDismiss() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Ask about ${onScreen.label}", style = MaterialTheme.typography.titleMedium)

            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val ring = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                FilledIconButton(
                    onClick = { if (speech.listening) speech.stop() else listen() },
                    enabled = !busy,
                    modifier = Modifier.size(96.dp).border((4 + 14 * speech.level).dp, if (speech.listening) ring else androidx.compose.ui.graphics.Color.Transparent, CircleShape),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (speech.listening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    ),
                ) {
                    Icon(if (speech.listening) Icons.Outlined.Stop else Icons.Outlined.Mic, if (speech.listening) "Stop listening" else "Start listening", Modifier.size(44.dp))
                }
            }
            Text(
                when {
                    busy && start != null -> "Working on it…"
                    busy -> "The assistant is still answering a message in the chat."
                    speech.listening -> "Listening… tap to stop"
                    countdown > 0 -> "Sending in $countdown…"
                    start == null -> "Tap the mic and say what to change, e.g. \"use peppers instead of broccoli\""
                    else -> "Tap the mic to ask something else"
                },
                Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // A speech problem stops mattering once they've typed or sent something.
            (if (permissionProblem) SpeechInput.NO_PERMISSION else speech.problem?.takeIf { start == null && !edited })?.let { p ->
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(p, style = MaterialTheme.typography.bodyMedium)
                        if (permissionProblem) TextButton(onClick = {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        }) { Text("Allow in Settings") }
                    }
                }
            }

            if (start == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text, { text = it; edited = true; countdown = 0; if (speech.listening) speech.cancel() },
                    Modifier.weight(1f).heightIn(min = 56.dp), placeholder = { Text("Or type here") }, maxLines = 4,
                )
                FilledIconButton(onClick = ::send, enabled = !busy && text.isNotBlank(), modifier = Modifier.size(56.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.Send, "Send")
                }
            }
            if (countdown > 0) TextButton(onClick = { countdown = 0; edited = true }, Modifier.fillMaxWidth()) { Text("Wait, let me change it") }

            start?.let { from -> TurnResult(items.drop(from), busy, mode == AgentMode.SERVER) { msg -> text = msg; send() } }
            if (start != null && !busy) {
                saved.mapNotNull { (id, title) -> savedAction?.invoke(id, title) }.forEach { (label, go) ->
                    Button(onClick = { speech.cancel(); go() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(label) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { speech.cancel(); onOpenChat() }, Modifier.weight(1f)) { Text("Open in chat") }
                OutlinedButton(onClick = { speech.cancel(); onDismiss() }, Modifier.weight(1f)) { Text("Done") }
            }
        }
    }
}

/** This turn's reply and changes. Lookups are counted rather than listed, so the changes stand out. */
@Composable
private fun TurnResult(items: List<ChatItem>, busy: Boolean, server: Boolean, ask: (String) -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val said = items.firstOrNull() as? ChatItem.User
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        said?.let { Text("“${it.text}”", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        val rest = items.drop(1)
        // On this phone, a tool that changed nothing has no undo; from the computer every action is listed.
        val lookups = rest.count { it is ChatItem.Action && !server && it.undoId == null && !it.isError && !it.summary.startsWith("Used your photo") }
        val changes = rest.filterIsInstance<ChatItem.Action>().filter { server || it.undoId != null || it.isError || it.summary.startsWith("Used your photo") }
        if (changes.isNotEmpty() || lookups > 0) SectionCard("What changed", note = if (lookups > 0) "Looked things up $lookups time${if (lookups == 1) "" else "s"}." else null) {
            changes.forEach { a ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        (if (a.isError) "⚠ " else "✓ ") + a.summary, Modifier.weight(1f).padding(vertical = 6.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (a.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                    a.undoId?.let { id ->
                        TextButton(onClick = {
                            scope.launch {
                                context.toast(withContext(Dispatchers.IO) { runCatching { c.store.undo(id); "Undone" }.getOrElse { it.message ?: "Couldn't undo" } })
                            }
                        }) { Text("Undo") }
                    }
                }
            }
            // Changes made on the computer arrive by sync and can't be undone here: ask the agent to put them back.
            if (server && changes.any { !it.isError } && !busy) TextButton(onClick = { ask("Undo what you just changed.") }, Modifier.padding(start = 8.dp)) { Text("Undo all of this") }
        }
        rest.forEach { item ->
            when (item) {
                is ChatItem.Assistant -> Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(remember(item.text) { ChatMarkdown.render(item.text) }, Modifier.padding(14.dp), style = MaterialTheme.typography.bodyLarge)
                }
                is ChatItem.Notice -> Text(item.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
                is ChatItem.Prices -> Text("Prices are waiting in the chat.", style = MaterialTheme.typography.bodyMedium)
                else -> {}
            }
        }
        if (busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp)); Text("Working…")
        }
    }
}

/** Reads a reply aloud, starting the phone's text-to-speech on first use. */
private fun speak(context: android.content.Context, holder: androidx.compose.runtime.MutableState<TextToSpeech?>, text: String) {
    if (text.isBlank()) return
    holder.value?.let { it.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply"); return }
    var engine: TextToSpeech? = null
    engine = TextToSpeech(context) { status -> if (status == TextToSpeech.SUCCESS) engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply") }
    holder.value = engine
}
