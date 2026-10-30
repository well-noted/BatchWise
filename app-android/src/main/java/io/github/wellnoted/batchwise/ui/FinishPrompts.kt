package io.github.wellnoted.batchwise.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlin.random.Random

private val CELEBRATIONS = listOf("Congratulations!" to "🎉", "Phew!" to "😮‍💨", "Hungry?" to "🍽️")

/**
 * A brief full-screen cheer when a batch is finished: a random phrase and emoji for about 1.5 seconds, a tap skips it,
 * and [onDone] runs once when it ends, to lead into the weigh dialog. With animations turned off in the system
 * settings there is nothing to show, so it goes straight to [onDone].
 */
@Composable
internal fun Celebration(onDone: () -> Unit) {
    val finish by rememberUpdatedState(onDone)
    val done = remember { booleanArrayOf(false) }
    fun end() { if (!done[0]) { done[0] = true; finish() } }
    val reduced = Settings.Global.getFloat(LocalContext.current.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    if (reduced) { LaunchedEffect(Unit) { end() }; return }

    val pick = rememberSaveable { Random.nextInt(CELEBRATIONS.size) }
    val (phrase, emoji) = CELEBRATIONS[pick]
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        shown.animateTo(1f, tween(250))
        delay(950)
        shown.animateTo(0f, tween(300))
        end()
    }
    Dialog(onDismissRequest = { end() }, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = true)) {
        Box(
            Modifier.fillMaxSize().alpha(shown.value).background(Color.Black.copy(alpha = 0.55f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { end() },
            Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(emoji, fontSize = 96.sp)
                Text(phrase, style = MaterialTheme.typography.headlineLarge, color = Color.White, textAlign = TextAlign.Center)
            }
        }
    }
}

/**
 * One meal for one person: no weighing, just whether to eat it now. Dismissing records nothing.
 */
@Composable
internal fun EatNowDialog(title: String, onEat: () -> Unit, onSave: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Eat it now?") },
        text = { Text(title) },
        confirmButton = { TextButton(onEat) { Text("Eat now") } },
        dismissButton = { TextButton(onSave) { Text("Save for later") } },
    )
}
