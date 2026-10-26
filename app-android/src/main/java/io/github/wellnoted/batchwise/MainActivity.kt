package io.github.wellnoted.batchwise

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.wellnoted.batchwise.ui.BatchWiseApp
import io.github.wellnoted.batchwise.ui.theme.BatchWiseTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openInboxIf(intent)
        val crash = CrashLog.last(this)
        setContent {
            BatchWiseTheme {
                var report by remember { mutableStateOf(crash) }
                val r = report
                if (r != null) {
                    CrashReport(r, onShare = { share(r) }, onContinue = { CrashLog.clear(this); report = null })
                } else {
                    BatchWiseApp()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openInboxIf(intent)
    }

    /** A tap on one of the app's phone notifications opens the notifications panel. */
    private fun openInboxIf(intent: Intent?) {
        if (intent?.action == OPEN_INBOX) io.github.wellnoted.batchwise.ui.FocusBus.openInbox.value = true
    }

    companion object {
        const val OPEN_INBOX = "io.github.wellnoted.batchwise.OPEN_INBOX"
    }

    private fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "BatchWise crash report")
            .putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Share crash report"))
    }
}

/** Shown on the launch after a crash, so the stack trace can be sent without a computer. */
@androidx.compose.runtime.Composable
private fun CrashReport(text: String, onShare: () -> Unit, onContinue: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("BatchWise crashed last time", style = MaterialTheme.typography.headlineSmall)
            Text("Sharing this report helps fix it. It holds the error and your phone model, no recipes or plans.", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onShare) { Text("Share report") }
                OutlinedButton(onClick = onContinue) { Text("Continue") }
            }
            Text(
                text, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()),
            )
        }
    }
}
