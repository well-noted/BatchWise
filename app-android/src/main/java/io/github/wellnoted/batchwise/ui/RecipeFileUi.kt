package io.github.wellnoted.batchwise.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.wellnoted.batchwise.AppContainer
import io.github.wellnoted.batchwise.core.interchange.OnConflict
import io.github.wellnoted.batchwise.data.RecipeTransfer
import io.github.wellnoted.batchwise.importing.PhotoCopier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A recipe file someone opened with BatchWise or shared to it, waiting to be shown. */
object RecipeFileBus {
    val incoming = MutableStateFlow<Uri?>(null)
}

/**
 * Writes recipes [ids] to a `.batchwise.json` file and opens the share sheet,
 * where it can go to another phone, a message or Files. Returns a problem to
 * show, or null.
 */
suspend fun shareRecipes(context: Context, c: AppContainer, ids: List<String>, photos: Boolean): String? {
    val file = withContext(Dispatchers.IO) {
        runCatching {
            val f = RecipeTransfer.export(c.store, ids, photo = if (photos) PhotoCopier::forSharing else null)
            RecipeTransfer.write(File(context.cacheDir, "exports"), f) to f.recipes.size
        }
    }
    return file.fold(
        onSuccess = { (f, n) ->
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
            val send = Intent(Intent.ACTION_SEND).setType("application/json")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, if (n == 1) "A recipe from BatchWise" else "$n recipes from BatchWise")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, if (n == 1) "Share recipe" else "Share recipes"))
            null
        },
        onFailure = { "Couldn't share: ${it.message}" },
    )
}

/** Share several recipes ([ids]) or every recipe (null), with photos or without. */
@Composable
fun ShareRecipesDialog(ids: List<String>?, onDone: () -> Unit) {
    val c = appContainer()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val all by rememberQuery(ids) { ids ?: store.summaries().map { it.id } }
    val list = all
    var photos by remember(list?.size) { mutableStateOf((list?.size ?: 0) <= RecipeTransfer.PHOTOS_BY_DEFAULT_UP_TO) }
    var busy by remember { mutableStateOf(false) }
    val n = list?.size ?: 0
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (ids == null) "Share all recipes" else if (n == 1) "Share 1 recipe" else "Share $n recipes") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Makes a BatchWise recipe file to send or save. Another phone with BatchWise can open it and add the recipes, with their ingredients, steps and foods.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Include photos", Modifier.weight(1f))
                    Switch(photos, { photos = it })
                }
                if (photos && n > RecipeTransfer.PHOTOS_BY_DEFAULT_UP_TO) Text("With photos the file can get large.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = n > 0 && !busy, onClick = {
                busy = true
                scope.launch {
                    shareRecipes(context, c, list.orEmpty(), photos)?.let(context::toast)
                    busy = false
                    onDone()
                }
            }) { Text(if (busy) "Making the file…" else "Share") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

/**
 * Opens a recipe file: says what's in it ("3 recipes: …"), asks what to do
 * with recipes already here, and imports it as one change that Undo takes back.
 */
@Composable
fun ImportRecipesDialog(uri: Uri, onDone: () -> Unit, onReview: () -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    ImportPreviewDialog(uri, "Reading the file…", "This file couldn't be read.", onDone, onReview) { c ->
        val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        RecipeTransfer.preview(c.store, text)
    }
}

/** The same for a web page's recipe: [link] is what was typed or shared. */
@Composable
fun ImportWebRecipeDialog(link: String, onDone: () -> Unit, onReview: () -> Unit = {}) {
    ImportPreviewDialog(link, "Opening the page…", "This page couldn't be opened.", onDone, onReview) { c ->
        io.github.wellnoted.batchwise.data.WebRecipeImport.fetch(c.store, link)
    }
}

/** Shows what [load] (run off the main thread) found and imports it. [key] restarts it. */
@Composable
private fun ImportPreviewDialog(
    key: Any,
    reading: String,
    unreadable: String,
    onDone: () -> Unit,
    onReview: () -> Unit,
    load: (AppContainer) -> RecipeTransfer.Preview,
) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var preview by remember(key) { mutableStateOf<RecipeTransfer.Preview?>(null) }
    var problem by remember(key) { mutableStateOf<String?>(null) }
    var replace by remember(key) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(key) {
        withContext(Dispatchers.IO) { runCatching { load(c) } }
            .onSuccess { preview = it }.onFailure { problem = it.message ?: unreadable }
    }

    fun import() {
        val p = preview ?: return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { RecipeTransfer.import(c.store, c.catalog, c.matching, p, c.imagesDir, if (replace) OnConflict.REPLACE else OnConflict.KEEP_BOTH) }
            }
            busy = false
            result.onSuccess { r ->
                UndoBus.offer(r.message(), r.localId)
                if (r.toReview > 0) onReview()
                onDone()
            }.onFailure { problem = "Couldn't import: ${it.message}" }
        }
    }

    val p = preview
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Import recipes") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    problem != null -> Text(problem!!, color = MaterialTheme.colorScheme.error)
                    p == null -> Text(reading)
                    else -> {
                        Text(p.summary)
                        if (p.conflicts.isNotEmpty()) {
                            val n = p.conflicts.size
                            Text(
                                if (n == 1) "\"${p.conflicts.single().existingTitle}\" is already here." else "$n of them are already here: ${p.conflicts.take(3).joinToString { it.existingTitle }}${if (n > 3) "…" else ""}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Choice("Keep both", "Add the new copy beside yours.", !replace) { replace = false }
                            Choice("Replace", "Use the new copy instead of yours. Meals planned with it stay planned.", replace) { replace = true }
                        }
                        Text("You can undo the import right after.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            if (problem == null) TextButton(enabled = p != null && !busy, onClick = ::import) { Text(if (busy) "Importing…" else "Import") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(if (problem != null) "Close" else "Cancel") } },
    )
}

@Composable
private fun Choice(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick)
        Column(Modifier.padding(start = 4.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
