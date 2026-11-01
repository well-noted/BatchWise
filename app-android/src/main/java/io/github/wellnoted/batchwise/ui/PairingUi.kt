package io.github.wellnoted.batchwise.ui

import android.content.Context
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.nayuki.qrcodegen.QrCode
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.data.BrowserLink
import io.github.wellnoted.batchwise.data.BrowserProfile
import io.github.wellnoted.batchwise.data.BrowserSignIn
import io.github.wellnoted.batchwise.data.BrowserSignInException
import io.github.wellnoted.batchwise.data.HttpTransport
import io.github.wellnoted.batchwise.data.Pairing
import io.github.wellnoted.batchwise.data.PairingLink
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.SyncWorker
import io.github.wellnoted.batchwise.data.ThisPhone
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
fun scanPairingCode(context: Context, onLink: (PairingLink?) -> Unit) = scanQr(context) { onLink(it?.let(Pairing::parse)) }

/** Opens the code scanner and returns the web app's sign-in link, if it was one. */
fun scanBrowserCode(context: Context, onLink: (BrowserLink?) -> Unit) = scanQr(context) { onLink(it?.let(BrowserSignIn::parse)) }

private fun scanQr(context: Context, onText: (String?) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { code -> onText(code.rawValue) }
        .addOnFailureListener { context.toast("Couldn't open the scanner: ${it.message}") }
}

private class BrowserSignInInfo(val pairedUrl: String?, val token: String?, val people: List<Person>, val me: String?)

/**
 * After scanning the QR on the web app's sign-in page: who the browser signs in as
 * (this phone's person unless another is picked, or the household), then the approval.
 * A QR from a server other than this phone's own is refused before anything is sent.
 */
@Composable
fun BrowserSignInDialog(link: BrowserLink, onDone: () -> Unit) {
    val info by rememberQuery {
        val household = store.household()
        val me = ThisPhone.personId(store, household)
        BrowserSignInInfo(
            store.meta(SyncClient.META_URL)?.takeIf { it.isNotBlank() },
            store.meta(SyncClient.META_TOKEN)?.takeIf { it.isNotBlank() },
            ThisPhone.firstPeople(household?.people.orEmpty().filter { it.kind == PersonKind.MEMBER }, me),
            me,
        )
    }
    val scope = rememberCoroutineScope()
    var choice by remember { mutableStateOf<BrowserProfile?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var signedInAs by remember { mutableStateOf<String?>(null) }
    val i = info
    val paired = i?.pairedUrl
    val refusal = when {
        i == null -> null
        paired == null || i.token == null ->
            "This phone isn't connected to a BatchWise server. Connect it in Settings → Sync and history → Server sync, then scan again."
        !BrowserSignIn.sameServer(link.serverUrl, paired) ->
            "This sign-in is for ${link.serverUrl}, but this phone syncs with $paired. Nothing was sent. Open the web app at ${paired.trimEnd('/')}/app/ and scan again."
        else -> null
    }
    // This phone's person by default; with none set, the first member, else the household.
    val picked = choice ?: i?.let { (it.me ?: it.people.firstOrNull()?.id)?.let(BrowserProfile::Member) ?: BrowserProfile.Household }
    fun nameOf(p: BrowserProfile?) = when (p) {
        is BrowserProfile.Member -> i?.people?.firstOrNull { it.id == p.personId }?.name ?: "you"
        else -> "the household"
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = {
            Text(
                when {
                    signedInAs != null -> "Browser signed in"
                    refusal != null -> "Can't sign in this browser"
                    i == null -> "Sign in a browser"
                    picked == BrowserProfile.Household -> "Sign in this browser for the household?"
                    else -> "Sign in this browser as ${nameOf(picked)}?"
                },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    i == null -> CircularProgressIndicator()
                    signedInAs != null -> Text("It's signed in $signedInAs. It can sign itself out from the web app.")
                    refusal != null -> Text(refusal)
                    else -> {
                        Text("The browser showing this code at ${link.serverUrl} gets its own sign-in to your household.")
                        Column(Modifier.selectableGroup()) {
                            i.people.forEach { p ->
                                ProfileOption(picked == BrowserProfile.Member(p.id), !busy, if (p.id == i.me) "${p.name} (this phone)" else p.name) {
                                    choice = BrowserProfile.Member(p.id)
                                }
                            }
                            ProfileOption(picked == BrowserProfile.Household, !busy, "For the household, without a profile") { choice = BrowserProfile.Household }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = {
            if (signedInAs != null || refusal != null) TextButton(onClick = onDone) { Text(if (signedInAs != null) "Done" else "Close") }
            else if (i != null && paired != null && i.token != null && picked != null) TextButton(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        // Always this phone's own server and token, never the address in the QR.
                        runCatching { BrowserSignIn.approve(HttpTransport(paired, i.token, readTimeoutMs = 30_000), link, picked) }
                    }
                    busy = false
                    result.onSuccess { signedInAs = if (picked == BrowserProfile.Household) "for the household" else "as ${nameOf(picked)}" }
                        .onFailure { e -> error = if (e is BrowserSignInException) e.message else "Couldn't reach the server: ${e.message}" }
                }
            }) { Text(if (busy) "Signing in…" else "Sign in") }
        },
        dismissButton = { if (signedInAs == null && refusal == null) TextButton(enabled = !busy, onClick = onDone) { Text("Cancel") } },
    )
}

@Composable
private fun ProfileOption(selected: Boolean, enabled: Boolean, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Text(label, Modifier.padding(start = 8.dp))
    }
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
