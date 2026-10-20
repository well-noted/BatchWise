package io.github.wellnoted.batchwise.ui

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Settings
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import io.github.wellnoted.batchwise.agent.AgentMode
import io.github.wellnoted.batchwise.agent.ChatItem
import io.github.wellnoted.batchwise.agent.ModelInfo
import io.github.wellnoted.batchwise.agent.Part
import io.github.wellnoted.batchwise.agent.ProviderKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/** A picked or captured photo, ready to send: the model's copy and a local thumbnail. */
private class Attachment(val image: Part.Image, val thumb: String)

/** Downscales a photo to a 1568 px long edge (enough detail for vision models) and base64-encodes it. */
private fun encodePhoto(resolver: ContentResolver, uri: Uri, cacheDir: File): Attachment? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1568) sample *= 2
    val bmp = resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }!!
    val k = 1568f / max(bmp.width, bmp.height)
    val scaled = if (k < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true) else bmp
    val bytes = ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    val thumb = File(cacheDir, "assistant-${System.nanoTime()}.jpg").also { it.writeBytes(bytes) }
    Attachment(Part.Image(Base64.encodeToString(bytes, Base64.NO_WRAP)), thumb.path)
}.getOrNull()

/** Chat with an assistant that can read and change BatchWise: plan, log a photo of a meal, build recipes and lists. */
@Composable
fun AssistantScreen(onBack: () -> Unit, onSettings: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val agent = c.agent
    val items by agent.items.collectAsState()
    val busy by agent.busy.collectAsState()
    var text by remember { mutableStateOf("") }
    val attachments = remember { mutableStateListOf<Attachment>() }
    val list = rememberLazyListState()
    LaunchedEffect(items.size) { if (items.isNotEmpty()) list.animateScrollToItem(items.lastIndex) }

    fun add(uri: Uri) = scope.launch {
        withContext(Dispatchers.IO) { encodePhoto(context.contentResolver, uri, context.cacheDir) }?.let { attachments += it }
            ?: context.toast("Couldn't read that photo")
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris -> uris.forEach { add(it) } }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) cameraUri?.let { add(it) } }

    val setup by rememberQuery { agent.settings.let { s -> s.mode to (s.mode == AgentMode.SERVER || !s.provider.needsKey || s.hasKey(s.provider)) } }
    val title = setup?.let { (mode, _) -> if (mode == AgentMode.SERVER) "Assistant · ${agent.settings.serverAgent}" else "Assistant · ${agent.settings.provider.label}" } ?: "Assistant"

    ScreenScaffold(title, onBack, actions = {
        TextButton(enabled = !busy && items.isNotEmpty(), onClick = { agent.clear() }) { Text("New chat") }
        IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Assistant settings") }
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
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
                        "Try: \"Log this as my lunch\" with a photo, \"What's planned this week?\", or \"Plan a high-protein dinner for both of us tomorrow\".",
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
                IconButton(onClick = {
                    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                    val f = File(dir, "photo-${System.currentTimeMillis()}.jpg")
                    cameraUri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                    camera.launch(cameraUri!!)
                }) { Icon(Icons.Outlined.PhotoCamera, "Take a photo") }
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
}

@Composable
private fun ChatRow(item: ChatItem) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    when (item) {
        is ChatItem.User -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 320.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.images.forEach { AsyncImage(File(it), null, contentScale = ContentScale.Crop, modifier = Modifier.size(160.dp)) }
                    Text(item.text)
                }
            }
        }
        is ChatItem.Assistant -> Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 340.dp)) {
            Text(item.text, Modifier.padding(12.dp))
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
        is ChatItem.Notice -> Text(item.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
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
    var hasKey by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf<List<ModelInfo>>(emptyList()) }
    var modelMenu by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            mode = s.mode; kind = s.provider; model = s.model(s.provider); ollama = s.ollamaUrl
            serverAgent = s.serverAgent; serverModel = s.serverModel; hasKey = s.hasKey(s.provider)
        }
    }
    val m = mode ?: return Loading()
    val k = kind ?: return Loading()

    fun save() = scope.launch(Dispatchers.IO) {
        s.mode = m; s.provider = k; s.setModel(k, model); s.ollamaUrl = ollama; s.serverAgent = serverAgent; s.serverModel = serverModel
        if (key.isNotBlank()) { s.setKey(k, key); hasKey = true }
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
                Text("Uses the Claude or ChatGPT subscription you're already signed in to on your computer. Your BatchWise server runs Claude Code or Codex there with the BatchWise tools, and this phone syncs the results. Needs the server connected (Profile → Server sync) and the bridge enabled on it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("claude-code" to "Claude Code", "codex" to "Codex").forEach { (id, label) -> FilterChip(serverAgent == id, { serverAgent = id }, label = { Text(label) }) }
                }
                OutlinedTextField(serverModel, { serverModel = it }, label = { Text("Model (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text(if (serverAgent == "claude-code") "e.g. opus, sonnet or haiku. Empty uses the CLI's default." else "Empty uses Codex's default.") })
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Button(onClick = { save() }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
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
