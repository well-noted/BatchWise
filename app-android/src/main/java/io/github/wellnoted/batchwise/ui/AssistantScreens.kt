package io.github.wellnoted.batchwise.ui

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import coil3.compose.AsyncImage
import io.github.wellnoted.batchwise.agent.AgentMode
import io.github.wellnoted.batchwise.agent.ChatItem
import io.github.wellnoted.batchwise.agent.ModelInfo
import io.github.wellnoted.batchwise.agent.Part
import io.github.wellnoted.batchwise.agent.ProviderKind
import io.github.wellnoted.batchwise.voice.VoiceEngines
import io.github.wellnoted.batchwise.voice.VoiceKeys
import io.github.wellnoted.batchwise.voice.VoicePrefs
import io.github.wellnoted.batchwise.voice.VoiceVendor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/** A picked or captured photo, ready to send: the model's copy and a local thumbnail. */
private class Attachment(val image: Part.Image, val thumb: String)

/**
 * Downscales a photo to a 1568 px long edge (enough detail for vision models) and base64-encodes it.
 * It's turned the right way up first: a camera saves its photos sideways with a note saying how to turn
 * them, and re-encoding drops the note, so the chat and a recipe made from the photo would show it sideways.
 */
private fun encodePhoto(resolver: ContentResolver, uri: Uri, cacheDir: File): Attachment? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1568) sample *= 2
    val bmp = resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }!!
    val rotation = runCatching { resolver.openInputStream(uri)!!.use { ExifInterface(it).rotationDegrees } }.getOrDefault(0)
    val k = 1568f / max(bmp.width, bmp.height)
    val scaled = if (k >= 1f && rotation == 0) bmp else {
        val m = Matrix().apply {
            if (k < 1f) postScale(k, k)
            if (rotation != 0) postRotate(rotation.toFloat())
        }
        Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
    val bytes = ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    val thumb = File(cacheDir, "assistant-${System.nanoTime()}.jpg").also { it.writeBytes(bytes) }
    Attachment(Part.Image(Base64.encodeToString(bytes, Base64.NO_WRAP)), thumb.path)
}.getOrNull()

/**
 * Chat with an assistant that can read and change BatchWise: plan, log a photo of a meal, build recipes and lists.
 * [starter] fills the message box, and [openCamera] opens the camera once, e.g. for "Add prices" from a receipt.
 */
@Composable
fun AssistantScreen(onBack: () -> Unit, onSettings: () -> Unit, starter: String? = null, openCamera: Boolean = false) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val agent = c.agent
    val items by agent.items.collectAsState()
    val busy by agent.busy.collectAsState()
    var text by rememberSaveable { mutableStateOf(starter.orEmpty()) }
    val attachments = remember { mutableStateListOf<Attachment>() }
    val list = rememberLazyListState()
    LaunchedEffect(items.size) { if (items.isNotEmpty()) list.animateScrollToItem(items.lastIndex) }
    // A reply the phone stopped waiting for (app closed, connection dropped) is collected when the chat opens.
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { agent.resumePending() } }

    fun add(uri: Uri) = scope.launch {
        withContext(Dispatchers.IO) { encodePhoto(context.contentResolver, uri, context.cacheDir) }?.let { attachments += it }
            ?: context.toast("Couldn't read that photo")
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris -> uris.forEach { add(it) } }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) cameraUri?.let { add(it) } }
    fun takePhoto() {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val f = File(dir, "photo-${System.currentTimeMillis()}.jpg")
        cameraUri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
        camera.launch(cameraUri!!)
    }
    var cameraOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (openCamera && !cameraOpened) { cameraOpened = true; takePhoto() } }

    val setup by rememberQuery { agent.settings.let { s -> s.mode to (s.mode == AgentMode.SERVER || s.readyProviders().isNotEmpty()) } }
    val serverWarnings by rememberQuery { io.github.wellnoted.batchwise.data.SyncClient.warnings(store) }
    val choice by agent.choice.collectAsState()
    var picking by remember { mutableStateOf(false) }

    ScreenScaffold("Assistant", onBack, actions = {
        TextButton(enabled = !busy && items.isNotEmpty(), onClick = { agent.clear() }) { Text("New chat") }
        IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Assistant settings") }
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().clickable(enabled = !busy) { picking = true }) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Answering", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(choice.providerLabel + " · " + (choice.model ?: "default model"), style = MaterialTheme.typography.titleSmall)
                    }
                    Icon(Icons.Outlined.ArrowDropDown, "Switch provider or model")
                }
            }
            // The computer's agents use the server's food search, which a missing food database leaves empty.
            if (choice.mode == AgentMode.SERVER) ServerWarnings(serverWarnings.orEmpty())
            if (setup?.second == false) {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Add an API key, or connect through your computer, to start.", Modifier.weight(1f))
                        TextButton(onClick = onSettings) { Text("Set up") }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (items.isEmpty()) item {
                    Text(
                        "Try: \"Log this as my lunch\" with a photo, \"What's planned this week?\", \"Plan a high-protein dinner for both of us tomorrow\", or a photo of a receipt to save its prices.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(items) { item -> ChatRow(item) }
                if (busy) item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp)); Text("Working…") } }
            }
            if (attachments.isNotEmpty()) LazyRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(attachments.toList()) { a ->
                    Box {
                        AsyncImage(File(a.thumb), null, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp))
                        Icon(Icons.Outlined.Close, "Remove", Modifier.align(Alignment.TopEnd).clickable { attachments.remove(a) })
                    }
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::takePhoto) { Icon(Icons.Outlined.PhotoCamera, "Take a photo") }
                IconButton(onClick = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Icon(Icons.Outlined.Image, "Add a photo") }
                OutlinedTextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 5)
                IconButton(enabled = !busy && (text.isNotBlank() || attachments.isNotEmpty()), onClick = {
                    val msg = text.trim().ifEmpty { "Here's a photo of what I'm eating. Log it." }
                    val atts = attachments.toList()
                    text = ""; attachments.clear()
                    scope.launch(Dispatchers.IO) { agent.send(msg, atts.map { it.image }, atts.map { it.thumb }) }
                }) { Icon(Icons.AutoMirrored.Outlined.Send, "Send") }
            }
        }
    }
    if (picking) ChoiceDialog(choice, onDismiss = { picking = false }) { agent.choose(it); picking = false }
}

/**
 * Switch who answers at any point: another model keeps the conversation, another provider or
 * agent picks it up from the chat so far.
 */
@Composable
private fun ChoiceDialog(current: io.github.wellnoted.batchwise.agent.Choice, onDismiss: () -> Unit, onPick: (io.github.wellnoted.batchwise.agent.Choice) -> Unit) {
    val agent = appContainer().agent
    val scope = rememberCoroutineScope()
    val serverAgents by agent.serverAgents.collectAsState()
    var ready by remember { mutableStateOf<List<ProviderKind>>(emptyList()) }
    var serverProblem by remember { mutableStateOf<String?>(null) }
    var mode by remember { mutableStateOf(current.mode) }
    var provider by remember { mutableStateOf(current.provider) }
    var apiModels by remember { mutableStateOf<Map<String, Result<List<ModelInfo>>>>(emptyMap()) }
    var other by remember { mutableStateOf("") }
    var defaultModel by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            ready = agent.settings.readyProviders()
            agent.refreshServerAgents().onFailure { serverProblem = it.message }
        }
    }
    LaunchedEffect(mode, provider) {
        other = ""
        defaultModel = withContext(Dispatchers.IO) { runCatching { agent.defaultModelFor(mode, provider) }.getOrNull() }
        if (mode == AgentMode.API && provider !in apiModels) {
            val kind = ProviderKind.valueOf(provider)
            val r = withContext(Dispatchers.IO) { agent.apiModels(kind) }
            apiModels = apiModels + (provider to r)
        }
    }
    fun pick(model: String?) = onPick(io.github.wellnoted.batchwise.agent.Choice(mode, provider, model))

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Who answers") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val options = serverAgents.orEmpty().map { Triple(AgentMode.SERVER, it.id, it.name + " (computer)") } +
                    ready.map { Triple(AgentMode.API, it.name, it.label + " (API)") }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    options.forEach { (m, id, label) -> FilterChip(mode == m && provider == id, { mode = m; provider = id }, label = { Text(label) }) }
                }
                if (serverAgents == null && serverProblem == null) Text("Checking your computer…", style = MaterialTheme.typography.bodySmall)
                if (serverAgents?.isEmpty() == true || serverProblem != null) Text(
                    "Claude Code and Codex aren't available" + (serverProblem?.let { ": $it" } ?: " on your server."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                val models: List<Pair<String, String>> = if (mode == AgentMode.SERVER) {
                    serverAgents.orEmpty().firstOrNull { it.id == provider }?.models.orEmpty().map { it.id to (it.name + (it.description?.let { d -> " · $d" } ?: "")) }
                } else apiModels[provider]?.getOrNull().orEmpty().map { it.id to (if (it.name != it.id) "${it.name} (${it.id})" else it.id) }
                val serverDefault = serverAgents.orEmpty().firstOrNull { it.id == provider }?.defaultModel
                ModelRow(
                    "Your default" + ((defaultModel ?: serverDefault)?.let { " ($it)" } ?: ""),
                    selected = current.sameProvider(io.github.wellnoted.batchwise.agent.Choice(mode, provider, null)) && current.model == defaultModel,
                ) { pick(defaultModel) }
                models.take(60).forEach { (id, label) ->
                    ModelRow(label, current.mode == mode && current.provider == provider && current.model == id) { pick(id) }
                }
                if (mode == AgentMode.API && apiModels[provider] == null) Text("Loading models…", style = MaterialTheme.typography.bodySmall)
                apiModels[provider]?.exceptionOrNull()?.let { Text(it.message ?: "Couldn't list models", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(other, { other = it }, Modifier.weight(1f), label = { Text("Another model") }, singleLine = true)
                    TextButton(enabled = other.isNotBlank(), onClick = { pick(other.trim()) }) { Text("Use") }
                }
                Text(
                    if (current.mode == mode && current.provider == provider) "Same conversation, new model."
                    else "Starts with ${options.firstOrNull { it.first == mode && it.second == provider }?.third ?: provider} and passes along the chat so far (not photos).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun ModelRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if (selected) Icon(Icons.Outlined.Check, "Current", tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ChatRow(item: ChatItem) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    when (item) {
        is ChatItem.User -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 320.dp).copyOnLongPress(item.text)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.about?.let { Text("🎙 Spoken on $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)) }
                    item.images.forEach { AsyncImage(File(it), null, contentScale = ContentScale.Crop, modifier = Modifier.size(160.dp)) }
                    Text(item.text)
                }
            }
        }
        is ChatItem.Assistant -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item.by?.let { Text(it, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 340.dp).copyOnLongPress(item.text)) {
                Text(remember(item.text) { ChatMarkdown.render(item.text) }, Modifier.padding(12.dp))
            }
        }
        is ChatItem.Action -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (item.isError) "⚠ " else "✓ ") + item.summary, Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            item.undoId?.let { id ->
                TextButton(onClick = {
                    scope.launch {
                        val msg = withContext(Dispatchers.IO) { runCatching { c.store.undo(id); "Undone" }.getOrElse { it.message ?: "Couldn't undo" } }
                        context.toast(msg)
                    }
                }) { Text("Undo") }
            }
        }
        is ChatItem.Notice -> Text(item.text, Modifier.copyOnLongPress(item.text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        is ChatItem.Prices -> PricesCard(item)
    }
}

/** Hold a message to copy it, as written (the Markdown, not the styled text). */
@Composable
private fun Modifier.copyOnLongPress(text: String): Modifier {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val context = LocalContext.current
    return pointerInput(text) {
        detectTapGestures(onLongPress = {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
            // Android 13+ shows its own copied confirmation.
            if (android.os.Build.VERSION.SDK_INT < 33) context.toast("Copied")
        })
    }
}

/** Prices read from a receipt: nothing is saved until the person ticks the right lines and saves. */
@Composable
private fun PricesCard(item: ChatItem.Prices) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keep = remember(item.id) { mutableStateListOf<Int>().apply { addAll(item.lines.indices) } }
    var saving by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val stores = item.lines.map { it.storeName }.distinct()
            Text("Prices" + (stores.singleOrNull()?.let { " at $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
            item.lines.forEachIndexed { i, l ->
                val on = i in keep
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (item.waiting) Modifier.pickable(on) { if (on) keep -= i else keep += i } else Modifier)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(l.product.name + " · " + io.github.wellnoted.batchwise.data.Money.format(l.product.priceCents ?: 0), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "for ${l.foodName}" + (if (stores.size > 1) " at ${l.storeName}" else "") +
                                (l.previousCents?.let { " · was ${io.github.wellnoted.batchwise.data.Money.format(it)}" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (item.waiting) PickedTick(on)
                }
            }
            when {
                item.undoId != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Saved.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = {
                        scope.launch {
                            val msg = withContext(Dispatchers.IO) { runCatching { c.store.undo(item.undoId); "Undone" }.getOrElse { it.message ?: "Couldn't undo" } }
                            context.toast(msg)
                        }
                    }) { Text("Undo") }
                }
                item.discarded -> Text("Not saved.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = keep.isNotEmpty() && !saving, onClick = {
                        saving = true
                        scope.launch {
                            withContext(Dispatchers.IO) { c.agent.approvePrices(item.id, keep.toSet()) }
                            saving = false
                        }
                    }) { Text(if (keep.size == item.lines.size) "Save all" else "Save ${keep.size}") }
                    OutlinedButton(onClick = { c.agent.discardPrices(item.id) }) { Text("Discard") }
                }
            }
        }
    }
}

/** Where the assistant runs, which provider and model, and API keys. */
@Composable
fun AssistantSettingsScreen(onBack: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = c.agent.settings
    var mode by remember { mutableStateOf<AgentMode?>(null) }
    var kind by remember { mutableStateOf<ProviderKind?>(null) }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var ollama by remember { mutableStateOf("") }
    var serverAgent by remember { mutableStateOf("claude-code") }
    var serverModel by remember { mutableStateOf("") }
    val serverAgents by c.agent.serverAgents.collectAsState()
    var serverMenu by remember { mutableStateOf(false) }
    var hasKey by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf<List<ModelInfo>>(emptyList()) }
    var modelMenu by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            mode = s.mode; kind = s.provider; model = s.model(s.provider); ollama = s.ollamaUrl
            serverAgent = s.serverAgent; serverModel = s.serverModel(s.serverAgent); hasKey = s.hasKey(s.provider)
        }
    }
    val m = mode ?: return Loading()
    val k = kind ?: return Loading()

    fun save() = scope.launch(Dispatchers.IO) {
        s.mode = m; s.provider = k; s.setModel(k, model); s.ollamaUrl = ollama; s.serverAgent = serverAgent; s.setServerModel(serverAgent, serverModel)
        if (key.isNotBlank()) { s.setKey(k, key); hasKey = true }
        // A new or empty chat picks up the new defaults; an ongoing one keeps what's in its header.
        if (c.agent.items.value.isEmpty()) c.agent.clear()
        withContext(Dispatchers.Main) { key = ""; context.toast("Saved") }
    }

    ScreenScaffold("Assistant settings", onBack) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Where it runs", style = MaterialTheme.typography.titleMedium)
            AgentMode.entries.forEach { opt -> FilterChip(m == opt, { mode = opt }, label = { Text(opt.label) }) }
            if (m == AgentMode.API) {
                Text("Pay-as-you-go with your own API key. The assistant's changes are made on this phone, can be undone from History, and sync like any edit.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Provider", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProviderKind.entries.forEach { p ->
                        FilterChip(k == p, {
                            kind = p
                            scope.launch(Dispatchers.IO) { val mm = s.model(p); val hk = s.hasKey(p); withContext(Dispatchers.Main) { model = mm; hasKey = hk; models = emptyList() } }
                        }, label = { Text(p.label) })
                    }
                }
                if (k.needsKey) {
                    OutlinedTextField(key, { key = it }, label = { Text(if (hasKey) "${k.label} API key (saved; type to replace)" else "${k.label} API key") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                        supportingText = { Text("Stored encrypted on this phone. " + when (k) {
                            ProviderKind.CLAUDE -> "Create one at console.anthropic.com."
                            ProviderKind.OPENAI -> "Create one at platform.openai.com."
                            ProviderKind.GEMINI -> "Create one at aistudio.google.com."
                            ProviderKind.OLLAMA -> ""
                        }) })
                } else {
                    OutlinedTextField(ollama, { ollama = it }, label = { Text("Ollama address") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        supportingText = { Text("The computer running Ollama, e.g. http://192.168.86.31:11434. Start it with OLLAMA_HOST=0.0.0.0 so the phone can reach it. Use a model with tool and vision support.") })
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(model, { model = it }, label = { Text("Model") }, singleLine = true, modifier = Modifier.weight(1f))
                    Box {
                        OutlinedButton(onClick = {
                            status = "Loading models…"
                            scope.launch {
                                if (key.isNotBlank()) withContext(Dispatchers.IO) { s.setKey(k, key); s.provider = k; s.ollamaUrl = ollama }
                                val r = withContext(Dispatchers.IO) { s.provider = k; s.ollamaUrl = ollama; s.provider().mapCatching { it.models() } }
                                r.onSuccess { models = it; modelMenu = true; status = null }.onFailure { status = it.message }
                            }
                        }) { Text("Pick") }
                        DropdownMenu(modelMenu, { modelMenu = false }) {
                            models.take(80).forEach { mi -> DropdownMenuItem(text = { Text(if (mi.name != mi.id) "${mi.name} (${mi.id})" else mi.id) }, onClick = { model = mi.id; modelMenu = false }) }
                        }
                    }
                }
                if (k == ProviderKind.CLAUDE) Text("Claude Opus 5.5 is the default. Claude Haiku 5.5 is much cheaper for simple logging.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text("Uses the Claude or ChatGPT subscription you're already signed in to on your computer. Your BatchWise server runs Claude Code or Codex there with the BatchWise tools, and this phone syncs the results. Needs the server connected (Settings → Sync and history → Server sync) and the bridge enabled on it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { c.agent.refreshServerAgents() } }
                Text("Default agent", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val agents = serverAgents?.takeIf { it.isNotEmpty() }?.map { it.id to it.name } ?: listOf("claude-code" to "Claude Code", "codex" to "Codex")
                    agents.forEach { (id, label) ->
                        FilterChip(serverAgent == id, {
                            // Save the model typed for the agent being left, then show the next one's.
                            val leaving = serverAgent; val typed = serverModel
                            serverAgent = id
                            scope.launch(Dispatchers.IO) { s.setServerModel(leaving, typed); val next = s.serverModel(id); withContext(Dispatchers.Main) { serverModel = next } }
                        }, label = { Text(label) })
                    }
                }
                val info = serverAgents?.firstOrNull { it.id == serverAgent }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(serverModel, { serverModel = it }, label = { Text("Default model on this phone") }, singleLine = true, modifier = Modifier.weight(1f),
                        supportingText = { Text("Empty uses the server's default" + (info?.defaultModel?.let { " ($it)" } ?: "") + ". Each phone keeps its own.") })
                    Box {
                        OutlinedButton(enabled = !info?.models.isNullOrEmpty(), onClick = { serverMenu = true }) { Text("Pick") }
                        DropdownMenu(serverMenu, { serverMenu = false }) {
                            info?.models.orEmpty().forEach { mi ->
                                DropdownMenuItem(text = { Text(mi.name + (mi.description?.let { " · $it" } ?: "")) }, onClick = { serverModel = mi.id; serverMenu = false })
                            }
                        }
                    }
                }
                if (serverAgents?.isEmpty() == true) Text("Your server doesn't offer Claude Code or Codex yet. Set BATCHWISE_ASSISTANT_CLAUDE or BATCHWISE_ASSISTANT_CODEX on it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Button(onClick = { save() }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
            HorizontalDivider()
            VoiceSettings()
            HorizontalDivider()
            Text("Or use the app you already have", style = MaterialTheme.typography.titleMedium)
            Text("Hands a message to the Claude, ChatGPT or Gemini app. They can't change BatchWise from there yet; that needs the server reachable from the internet.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Estimate the calories, protein, carbs and fat of this meal.")
                context.startActivity(Intent.createChooser(send, "Open in"))
            }) { Text("Open in another AI app") }
        }
    }
}

/** The mic on recipes and prep sessions. Saved as soon as they're switched. */
@Composable
private fun VoiceSettings() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val s = c.agent.settings
    var autoSend by remember { mutableStateOf<Boolean?>(null) }
    var readAloud by remember { mutableStateOf<Boolean?>(null) }
    var prefs by remember { mutableStateOf<VoicePrefs?>(null) }
    var advanced by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { autoSend = s.voiceAutoSend; readAloud = s.voiceReadAloud; prefs = VoicePrefs.load(c.store) } }
    fun change(next: VoicePrefs) { prefs = next; scope.launch(Dispatchers.IO) { VoicePrefs.save(c.store, next) } }
    Text("Speaking to the assistant", style = MaterialTheme.typography.titleMedium)
    Text("Hold the mic on a recipe or prep session, say what to change, and let go. It knows what's on the screen, so \"use peppers instead of broccoli\" works.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SwitchRow("Use the old tap-to-open voice sheet", "Tap the mic to open a sheet instead of holding it.", prefs?.oldSheet) { v -> prefs?.let { change(it.copy(oldSheet = v)) } }
    SwitchRow("Send when I stop talking", "In the voice sheet. Otherwise, check the words and tap Send.", autoSend) { v -> autoSend = v; scope.launch(Dispatchers.IO) { s.voiceAutoSend = v } }
    SwitchRow("Read replies aloud", "For when your hands are busy.", readAloud) { v -> readAloud = v; scope.launch(Dispatchers.IO) { s.voiceReadAloud = v } }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide voice engines" else "Voice engines (advanced)") }
    if (advanced) prefs?.let { p -> VoiceEngineSettings(p, ::change) }
}

/** Cloud voice choices. Nothing is sent anywhere unless a cloud engine is chosen and its key is saved. */
@Composable
private fun VoiceEngineSettings(p: VoicePrefs, change: (VoicePrefs) -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val keys = remember { VoiceKeys(c.store, c.agent.settings) }
    val cloud = VoiceVendor.entries.filter { it.speechToText }
    var saved by remember { mutableStateOf(cloud.associateWith { false }) }
    var typed by remember { mutableStateOf(cloud.associateWith { "" }) }
    LaunchedEffect(Unit) { saved = withContext(Dispatchers.IO) { cloud.associateWith { keys.hasOwn(it) } } }
    val note = remember(p, saved) { VoiceEngines.resolve(p, { v -> saved[v] == true || keys.has(v) }).notes }

    @Composable
    fun choice(title: String, current: VoiceVendor?, pick: (VoiceVendor?) -> Unit) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.FilterChip(current == null, { pick(null) }, { Text("Phone") })
            cloud.forEach { v -> androidx.compose.material3.FilterChip(current == v, { pick(v) }, { Text(v.label) }) }
        }
    }
    Text("The phone's own speech recognition and voice are used unless you pick another here. They need no key and keep your voice on the phone.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    choice("Understand my voice with", p.stt) { change(p.copy(stt = it)) }
    choice("Read replies with", p.tts) { change(p.copy(tts = it)) }
    SwitchRow("Realtime conversation", "Talk back and forth instead of one message at a time. Needs a key.", p.realtime) { change(p.copy(realtime = it)) }
    cloud.forEach { v ->
        androidx.compose.material3.OutlinedTextField(
            typed.getValue(v), { typed = typed + (v to it) }, Modifier.fillMaxWidth(),
            label = { Text("${v.label} key" + if (saved[v] == true) " (saved)" else "") },
            singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = {
                    val key = typed.getValue(v)
                    scope.launch(Dispatchers.IO) { keys.set(v, key); saved = saved + (v to key.isNotBlank()) }
                    typed = typed + (v to "")
                }, enabled = typed.getValue(v).isNotBlank() || saved[v] == true) { Text(if (typed.getValue(v).isBlank()) "Remove" else "Save") }
            },
        )
    }
    Text("Anthropic has no speech models. It stays the text model behind the assistant, which you pick above.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    note.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
}

@Composable
private fun SwitchRow(title: String, note: String, value: Boolean?, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = value != null) { onChange(value != true) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.material3.Switch(value == true, onChange, enabled = value != null)
    }
}
