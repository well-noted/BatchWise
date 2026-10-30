package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.cooking.CookedSplit

private enum class WeighIn(val label: String) { GRAMS("Grams"), OUNCES("Ounces"), POUNDS("Lb & oz") }

private const val G_PER_OZ = 28.349523125

/**
 * Saving a portioned batch to the Kitchen. [onSave] gets the weighed grams
 * (null when nothing was weighed), who is eating a portion now, and whether
 * the batch stays as one dish to cut portions from.
 */
internal class PortionSave(val label: String, val onSave: (grams: Double?, eatingNow: Set<String>, whole: Boolean) -> Unit)

/**
 * Weigh the cooked batch, and each person's containers get their share:
 * "Thomas eats 1 lb 3.8 oz per portion over 2 days". Works for food already
 * made and for recipes with no nutrition yet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PortionCalculatorDialog(
    shares: List<CookedSplit.Share>,
    nameOf: (String) -> String,
    avatarOf: (String) -> String,
    basis: String,
    units: WeightUnits,
    onDismiss: () -> Unit,
    save: PortionSave? = null,
) {
    var eatingNow by rememberSaveable { mutableStateOf(setOf<String>()) }
    var whole by rememberSaveable { mutableStateOf(false) }
    var unit by rememberSaveable { mutableStateOf(if (units == WeightUnits.OUNCES) WeighIn.POUNDS else WeighIn.GRAMS) }
    var first by rememberSaveable { mutableStateOf("") }
    var second by rememberSaveable { mutableStateOf("") }
    fun num(s: String) = s.replace(',', '.').toDoubleOrNull() ?: 0.0
    val grams = when (unit) {
        WeighIn.GRAMS -> num(first)
        WeighIn.OUNCES -> num(first) * G_PER_OZ
        WeighIn.POUNDS -> (num(first) * 16 + num(second)) * G_PER_OZ
    }
    val show = if (unit == WeighIn.GRAMS) WeightUnits.GRAMS else WeightUnits.OUNCES
    val portions = CookedSplit.split(grams, shares)
    fun fmt(g: Double): String = if (unit != WeighIn.POUNDS) Measures.weight(g, show) else {
        val oz = Math.round(g / G_PER_OZ * 10) / 10.0
        val lb = (oz / 16).toInt()
        val rest = Math.round((oz - lb * 16) * 10) / 10.0
        if (lb == 0) "$rest oz" else "$lb lb" + if (rest > 0) " $rest oz" else ""
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            if (save == null) TextButton(onClick = onDismiss) { Text("Done") }
            else TextButton(onClick = { save.onSave(grams.takeIf { it > 0 }, eatingNow, whole) }) { Text(save.label) }
        },
        dismissButton = if (save == null) null else ({ TextButton(onClick = onDismiss) { Text("Close") } }),
        title = { Text("Portion calculator") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Enter the weight of the cooked meal, without the pot.", style = MaterialTheme.typography.bodyMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    WeighIn.entries.forEachIndexed { i, u ->
                        SegmentedButton(unit == u, { unit = u }, SegmentedButtonDefaults.itemShape(i, WeighIn.entries.size)) { Text(u.label, maxLines = 1) }
                    }
                }
                val keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(first, { first = it }, Modifier.weight(1f), singleLine = true, keyboardOptions = keyboard,
                        label = { Text(when (unit) { WeighIn.GRAMS -> "g"; WeighIn.OUNCES -> "oz"; WeighIn.POUNDS -> "lb" }) })
                    if (unit == WeighIn.POUNDS) OutlinedTextField(second, { second = it }, Modifier.weight(1f), singleLine = true, keyboardOptions = keyboard, label = { Text("oz") })
                }
                if (portions.isEmpty()) Text(basis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                portions.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Avatar(avatarOf(p.personId), 36)
                        Column {
                            Text(nameOf(p.personId), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Eats ${fmt(p.perPortionGrams)} per portion" +
                                    if (p.containers > 1) ", ${p.containers} portions" else "",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (p.containers > 1) Text("(Total ${fmt(p.totalGrams)})", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (portions.isNotEmpty()) Text(basis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (save != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Keep it as one dish", style = MaterialTheme.typography.bodyLarge)
                            Text("A lasagna, pizza or cake: one container, and each portion shows its share of it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        androidx.compose.material3.Switch(whole, { whole = it })
                    }
                    Text("Eating one now", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        shares.forEach { sh ->
                            val on = sh.personId in eatingNow
                            FilterChip(on, { eatingNow = if (on) eatingNow - sh.personId else eatingNow + sh.personId }, label = { Text(nameOf(sh.personId)) })
                        }
                    }
                }
            }
        },
    )
}
