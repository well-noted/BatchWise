package io.github.wellnoted.batchwise.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.wellnoted.batchwise.data.AppJson
import io.github.wellnoted.batchwise.importing.ImportResult
import io.github.wellnoted.batchwise.importing.ImportWorker
import kotlin.math.roundToInt

@Composable
fun ImportScreen(onBack: () -> Unit, onReview: () -> Unit, onBrowse: () -> Unit) {
    val context = LocalContext.current
    val work by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ImportWorker.UNIQUE) }.collectAsState(emptyList())
    val running = work.firstOrNull { !it.state.isFinished }
    val result by rememberQuery(running == null) {
        store.meta(ImportWorker.META_RESULT)?.let { AppJson.decodeFromString(ImportResult.serializer(), it) }
    }
    val hasHousehold by rememberQuery { store.household()?.people?.isNotEmpty() == true }

    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
            ImportWorker.start(context, uri)
        }
    }

    var recipeFile by remember { mutableStateOf<android.net.Uri?>(null) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> recipeFile = uri }
    recipeFile?.let { ImportRecipesDialog(it, onDone = { recipeFile = null }, onReview = onReview) }

    var link by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf<String?>(null) }
    opening?.let { ImportWebRecipeDialog(it, onDone = { opening = null }, onReview = onReview) }

    ScreenScaffold("Import", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("From a web page", style = MaterialTheme.typography.titleLarge)
            Text(
                "Paste the address of a recipe page. Most recipe sites list the ingredients and steps in a way BatchWise can read. You'll see the recipe before it's added.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                link, { link = it }, label = { Text("Web address") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (link.isNotBlank()) opening = link.trim() }),
            )
            Button(enabled = hasHousehold == true && link.isNotBlank(), onClick = { opening = link.trim() }, modifier = Modifier.fillMaxWidth()) {
                Text("Import from the page")
            }
            androidx.compose.material3.HorizontalDivider()
            Text("Recipes from a BatchWise file", style = MaterialTheme.typography.titleLarge)
            Text(
                "A .batchwise.json file someone shared from BatchWise, or that you saved. You'll see what's in it before anything is added.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(enabled = hasHousehold == true, onClick = { pickFile.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
                Text("Import recipes")
            }
            androidx.compose.material3.HorizontalDivider()
            Text("From another app's export file", style = MaterialTheme.typography.titleLarge)
            Text(
                "Pick the export folder (the one with recipes.json and images/). Recipes and photos are copied into this app's private storage and never leave the phone. " +
                    "Importing again updates recipes in place and keeps your ingredient matches.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (hasHousehold == false) Text("Set up the household first: servings are sized from it.", color = MaterialTheme.colorScheme.error)
            Button(enabled = running == null && hasHousehold == true, onClick = { pick.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                Text(if (result?.import != null) "Import again" else "Pick export folder")
            }
            running?.let { ProgressCard(it) }
            if (running == null) result?.let { ResultCard(it, onReview, onBrowse) }
        }
    }
}

@Composable
private fun ProgressCard(w: WorkInfo) {
    val phase = w.progress.getString(ImportWorker.KEY_PHASE) ?: "Starting"
    val done = w.progress.getInt(ImportWorker.KEY_DONE, 0)
    val total = w.progress.getInt(ImportWorker.KEY_TOTAL, 0)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(phase, style = MaterialTheme.typography.titleSmall)
            if (total > 0) {
                LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                Text("$done of $total", style = MaterialTheme.typography.bodySmall)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (done > 0) Text("$done so far", style = MaterialTheme.typography.bodySmall)
            }
            Text("You can leave the app. The import keeps going, and if it's interrupted just run it again.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ResultCard(r: ImportResult, onReview: () -> Unit, onBrowse: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (r.error != null) {
                Text("Import failed", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                Text(r.error)
                return@Column
            }
            val i = r.import ?: return@Column
            Text("Last import", style = MaterialTheme.typography.titleSmall)
            Text("${i.recipes} recipes imported (${i.changed} new or updated)")
            Text("${i.skippedEmpty} placeholder record(s) skipped")
            Text("${i.photosCopied} photos copied, ${i.photosExisting} already there, ${i.photosMissing} missing, ${i.photosFailed} failed")
            Text("${i.sizeVariants} size variants hidden in browse")
            if (i.atwaterOutliers > 0) Text("${i.atwaterOutliers} recipes whose stated calories don't match their own macros (a second look may help)", style = MaterialTheme.typography.bodySmall)
            if (i.truncated) Text("The file was cut off; every complete recipe was kept.", color = MaterialTheme.colorScheme.error)
            if (i.failed.isNotEmpty()) Text("${i.failed.size} record(s) failed: ${i.failed.take(3).joinToString("; ")}", color = MaterialTheme.colorScheme.error)
            Text("One serving is sized at ${i.servingKcal.roundToInt()} kcal (the household's combined dinner).", style = MaterialTheme.typography.bodySmall)
            Text("Took ${(i.recipesMillis + i.photosMillis) / 1000} s (recipes ${i.recipesMillis / 1000} s, photos ${i.photosMillis / 1000} s).", style = MaterialTheme.typography.bodySmall)
            r.matching?.let { m ->
                Text("Matching", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                Text("${m.distinctNames} ingredient names: ${m.automatic} matched automatically, ${m.remembered} from your confirmations, ${m.needsReview + m.noCandidates} need you")
                Text("${m.portionable} of ${m.recipes} recipes can be portioned now")
                TextButton(onClick = onReview) { Text("Review ingredient matches") }
            }
            TextButton(onClick = onBrowse) { Text("Browse recipes") }
        }
    }
}
