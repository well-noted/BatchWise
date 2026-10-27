package io.github.wellnoted.batchwise.ui

import android.content.Context
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.nayuki.qrcodegen.QrCode
import io.github.wellnoted.batchwise.data.Pairing
import io.github.wellnoted.batchwise.data.PairingLink
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A QR code drawn from [text], black on white so any camera reads it in dark mode too. */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier) {
    val qr = remember(text) { QrCode.encodeText(text, QrCode.Ecc.MEDIUM) }
    Box(modifier.background(Color.White).padding(12.dp)) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
            val cell = size.width / qr.size
            for (y in 0 until qr.size) for (x in 0 until qr.size) {
                if (qr.getModule(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

private val EXPIRES = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

/** On a paired phone: a one-use code for adding another phone to the household. */
@Composable
fun AddPhoneDialog(onDismiss: () -> Unit) {
    val c = appContainer()
    val offer by produceState<Result<io.github.wellnoted.batchwise.data.PairingOffer>?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching { Pairing.offer(SyncClient.configured(c.store) ?: error("This phone isn't connected to a server.")) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add another phone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val o = offer
                when {
                    o == null -> CircularProgressIndicator()
                    o.isFailure -> Text("Couldn't get a pairing code: ${o.exceptionOrNull()?.message}")
                    else -> {
                        val p = o.getOrThrow()
                        QrImage(p.uri, Modifier.fillMaxWidth())
                        Text("On the other phone, scan this with the camera, or open BatchWise and tap Scan pairing code in Settings → Sync and history → Server sync.")
                        Text(
                            "Works once, until ${runCatching { EXPIRES.format(Instant.parse(p.expiresAt)) }.getOrDefault(p.expiresAt)}. The new phone gets its own device token, so nobody copies a secret.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** Opens Google's code scanner (no camera permission needed) and returns a pairing link, if it was one. */
fun scanPairingCode(context: Context, onLink: (PairingLink?) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { code -> onLink(code.rawValue?.let(Pairing::parse)) }
        .addOnFailureListener { context.toast("Couldn't open the scanner: ${it.message}") }
}

/** Confirms joining a household's server, then redeems the code. */
@Composable
fun JoinServerDialog(link: PairingLink, onDone: (joined: Boolean) -> Unit) {
    val c = appContainer()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone(false) },
        title = { Text("Join ${link.serverName ?: "this server"}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This phone will sync its plans, recipes and lists with ${link.serverUrl}.")
                if (c.syncConfigured()) Text("It replaces the server this phone is connected to now.", color = MaterialTheme.colorScheme.tertiary)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { Pairing.redeem(c.store, link, "${Build.MANUFACTURER} ${Build.MODEL}".trim()) }
                    }
                    busy = false
                    result.onSuccess {
                        SyncWorker.schedulePeriodic(context)
                        SyncWorker.now(context)
                        context.toast("Joined ${it.serverName}. Syncing now.")
                        onDone(true)
                    }.onFailure { e ->
                        error = when {
                            e.message?.contains("HTTP 4") == true -> "That code has expired or was already used. Ask for a new one."
                            else -> "Couldn't reach the server: ${e.message}"
                        }
                    }
                }
            }) { Text(if (busy) "Joining…" else "Join") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { onDone(false) }) { Text("Cancel") } },
    )
}
