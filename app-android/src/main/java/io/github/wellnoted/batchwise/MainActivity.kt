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
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.PausableMonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import io.github.wellnoted.batchwise.ui.BatchWiseApp
import io.github.wellnoted.batchwise.ui.theme.BatchWiseTheme
import io.github.wellnoted.batchwise.ui.theme.Motion
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openInboxIf(intent)
        if (savedInstanceState == null) openRecipeFileIf(intent)
        val crash = CrashLog.last(this)
        setContent(motionRecomposer()) {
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

    /**
     * The recomposer the screens run in: Compose's usual one, except that its
     * animations finish at once while the Reduce motion setting is on
     * ([Motion]), and its frames pause while the app is out of sight.
     */
    private fun motionRecomposer(): Recomposer {
        val clock = PausableMonotonicFrameClock(AndroidUiDispatcher.CurrentThread[MonotonicFrameClock]!!)
        val scale = object : MotionDurationScale {
            override val scaleFactor: Float get() = if (Motion.reduced) 0f else 1f
        }
        val context = AndroidUiDispatcher.CurrentThread + clock + scale
        val recomposer = Recomposer(context)
        lifecycleScope.launch(context, start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> clock.resume()
                Lifecycle.Event.ON_STOP -> clock.pause()
                Lifecycle.Event.ON_DESTROY -> recomposer.cancel()
                else -> {}
            }
        })
        return recomposer
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openInboxIf(intent)
        openRecipeFileIf(intent)
    }

    /** A recipe file opened with BatchWise, or shared to it, is shown before it's imported. */
    private fun openRecipeFileIf(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java)
            else -> null
        } ?: return
        io.github.wellnoted.batchwise.ui.RecipeFileBus.incoming.value = uri
    }

    /** A tap on one of the app's phone notifications opens the notifications panel. */
    private fun openInboxIf(intent: Intent?) {
        if (intent?.action == OPEN_INBOX) io.github.wellnoted.batchwise.ui.FocusBus.openInbox.value = true
        if (intent?.action == OPEN_TIMERS) io.github.wellnoted.batchwise.ui.FocusBus.openTimers.value = true
        if (intent?.action == OPEN_COOK) {
            val ids = intent.getStringExtra(EXTRA_RECIPES).orEmpty().split(',').filter { it.isNotBlank() }
            if (ids.isNotEmpty()) io.github.wellnoted.batchwise.ui.FocusBus.openCook.value =
                io.github.wellnoted.batchwise.ui.CookTarget(ids, intent.getStringExtra(EXTRA_FROM), intent.getStringExtra(EXTRA_TO))
        }
    }

    companion object {
        const val OPEN_INBOX = "io.github.wellnoted.batchwise.OPEN_INBOX"
        const val OPEN_TIMERS = "io.github.wellnoted.batchwise.OPEN_TIMERS"
        const val OPEN_COOK = "io.github.wellnoted.batchwise.OPEN_COOK"
        const val EXTRA_RECIPES = "cook_recipes"
        const val EXTRA_FROM = "cook_from"
        const val EXTRA_TO = "cook_to"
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
