package io.github.wellnoted.batchwise.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.inventory.ThawMeal
import io.github.wellnoted.batchwise.core.inventory.ThawStep
import io.github.wellnoted.batchwise.data.Thaw
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * "Take out tonight": frozen things the planned meals need moved to the
 * fridge, each with Moved. [later] lists the evenings after tonight (Week).
 */
@Composable
internal fun ThawCard(tonight: List<ThawStep>, later: Map<IsoDate, List<ThawStep>>, household: Household, modifier: Modifier = Modifier) {
    if (tonight.isEmpty() && later.isEmpty()) return
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.AcUnit, null)
                Text(if (tonight.isNotEmpty()) "Take out tonight" else "Take out of the freezer", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            }
            tonight.forEach { ThawRow(it, household) }
            if (later.isNotEmpty()) {
                if (tonight.isNotEmpty()) HorizontalDivider()
                later.forEach { (date, steps) ->
                    Text(evening(date), style = MaterialTheme.typography.labelLarge)
                    steps.forEach { ThawRow(it, household, compact = true) }
                }
            }
            RemindMe("Remind me in the evening")
        }
    }
}

/** One step, with Moved. [compact] leaves out the timing for evenings still ahead. */
@Composable
internal fun ThawRow(step: ThawStep, household: Household, compact: Boolean = false) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(step.name + if (step.amount != "all of it") " · ${step.amount}" else "", fontWeight = FontWeight.SemiBold)
            Text("For " + step.meals.joinToString { mealText(it, household) }, style = MaterialTheme.typography.bodySmall)
            if (!compact || step.status != "planned") Text(
                whenText(step),
                style = MaterialTheme.typography.bodySmall,
                color = if (step.status == "too_late") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalButton(onClick = {
            scope.launch {
                val today = Dates.today().toString()
                val id = withContext(Dispatchers.IO) { c.store.commit("Take ${step.name} out of the freezer", listOf(Thaw.moveChange(step, today))) }
                UndoBus.offer("${step.name} is in the ${step.to.title.lowercase()}", id)
            }
        }) { Text("Moved") }
    }
}

/** Asks once for notification permission so the daily reminders can show. */
@Composable
internal fun RemindMe(label: String) {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) TextButton(onClick = { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text(label) }
}

private fun mealText(m: ThawMeal, household: Household): String {
    val occasion = household.occasionsOn(m.date).firstOrNull { it.first == m.occasionId }?.second ?: m.occasionId
    val names = m.people.mapNotNull { household.person(it)?.name }
    return "${dayTitle(LocalDate.parse(m.date)).let { if (it == "Today" || it == "Tomorrow") it.lowercase() else it }} ${occasion.lowercase()}" +
        if (names.isNotEmpty()) " (${names.joinToString()})" else ""
}

private fun whenText(s: ThawStep): String = when (s.status) {
    "too_late" -> s.quickThaw ?: "Too late to thaw in the ${s.to.title.lowercase()}."
    "due" -> "Move it to the ${s.to.title.lowercase()} now: it takes about ${s.thawHours} hours."
    else -> "Into the ${s.to.title.lowercase()} by ${clock(s.moveBy)} ${evening(s.moveBy.take(10)).lowercase()}: about ${s.thawHours} hours."
}

private fun evening(date: IsoDate): String {
    val d = LocalDate.parse(date)
    return when (d) {
        Dates.today() -> "Tonight"
        Dates.today().plusDays(1) -> "Tomorrow evening"
        else -> d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()) + " evening"
    }
}

/** "8 pm" from `2026-10-26T20:00`. */
private fun clock(t: String): String {
    val h = t.substring(11, 13).toInt()
    val m = t.substring(14, 16)
    val h12 = if (h % 12 == 0) 12 else h % 12
    return "$h12${if (m != "00") ":$m" else ""} ${if (h < 12) "am" else "pm"}"
}
