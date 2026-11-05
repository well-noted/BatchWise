package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Grain
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.inventory.BeanPrep
import io.github.wellnoted.batchwise.core.inventory.BeanType
import io.github.wellnoted.batchwise.core.inventory.BeanTypes
import io.github.wellnoted.batchwise.core.inventory.Beans
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrepItem
import io.github.wellnoted.batchwise.core.units.UnitSystem
import io.github.wellnoted.batchwise.data.PrepWarnings
import io.github.wellnoted.batchwise.data.SyncClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal fun WeightUnits.system(): UnitSystem = if (this == WeightUnits.GRAMS) UnitSystem.METRIC else UnitSystem.US

/**
 * The household's "cook my own beans" switch. On, a planned meal that needs beans with none cooked at home gets a
 * prompt in Notifications, and shopping lists stop adding canned beans a home batch can cover. Off (the default) means
 * no prompts. It syncs, so every phone and assistant sees it.
 */
@Composable
internal fun HomemadeBeansSetting() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val on by rememberQuery { PrepWarnings.homemadeBeans(store) }
    SettingSwitch(
        Icons.Filled.Grain, Tint.Orange, "Cook my own beans",
        "For everyone in the household. Meals that need beans remind you when to start soaking, and shopping lists skip canned beans a home batch covers.",
        on == true,
    ) { v ->
        scope.launch(Dispatchers.IO) {
            PrepWarnings.setHomemadeBeans(c.store, v)
            runCatching { SyncClient.configured(c.store)?.sync() }
        }
    }
}

/**
 * The one sheet for prep ahead of a meal: what it's for and when to start, with Start. Which beans, soaking or not and
 * the dry weight are behind "Change", in the units this phone shows.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun PrepSheet(item: UpcomingPrepItem, onDismiss: () -> Unit, onStarted: (String) -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val units = WeightUnits.of(c.store)
    val system = units.system()
    var changing by remember { mutableStateOf(false) }
    var type by remember { mutableStateOf(BeanTypes.ALL.first { it.id == item.beanType }) }
    var soak by remember { mutableStateOf(item.soak) }
    var release by remember { mutableStateOf(item.releaseMinutes.toString()) }
    var amount by remember {
        mutableStateOf(if (units == WeightUnits.OUNCES) "${(item.dryGrams / 28.349523125 * 10).roundToInt() / 10.0}" else "${item.dryGrams.roundToInt()}")
    }
    val dryGrams = amount.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }?.let { Measures.toGrams(it, units) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Cook ${type.label}", style = MaterialTheme.typography.titleLarge)
            Text(item.reason(system), style = MaterialTheme.typography.bodyMedium)
            Text(
                "Nothing goes in the inventory until it's cooked and you say how much you got.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                enabled = dryGrams != null,
                onClick = {
                    val grams = dryGrams ?: return@Button
                    scope.launch {
                        val change = PrepWarnings.startChange(type, grams, soak, Dates.today().toString(), release.toIntOrNull()?.coerceIn(0, 60) ?: BeanPrep.DEFAULT_RELEASE_MINUTES)
                        val id = withContext(Dispatchers.IO) { c.store.commit("Start ${change.item.name}", listOf(change)) }
                        UndoBus.offer("Started ${change.item.name}", id)
                        onStarted(change.item.id)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (soak) "Start soaking" else "Start cooking beans") }
            TextButton(onClick = { changing = !changing }) {
                Text("Change")
                Icon(if (changing) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            if (changing) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (BeanTypes.ALL.filter { it != BeanTypes.GENERIC || item.beanType == BeanTypes.GENERIC.id }).forEach { t: BeanType ->
                        FilterChip(type == t, { type = t }, label = { Text(t.label.replaceFirstChar { it.uppercase() }) })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("I soak them overnight first", Modifier.weight(1f))
                    Switch(soak, { soak = it })
                }
                OutlinedTextField(
                    release, { release = it.filter(Char::isDigit).take(2) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Pressure release (minutes)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    amount, { amount = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Dry beans (${if (units == WeightUnits.OUNCES) "oz" else "g"})") },
                    supportingText = { dryGrams?.let { Text("About ${Beans.weightText(it * type.yield, system)} cooked, ${BeanPrep.FRIDGE_DAYS} days in the fridge") } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        }
    }
}

/** Starts the batch as suggested, in one tap. */
@Composable
internal fun PrepStartButton(item: UpcomingPrepItem, modifier: Modifier = Modifier) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    androidx.compose.material3.FilledTonalButton(
        onClick = {
            val type = BeanTypes.ALL.first { it.id == item.beanType }
            scope.launch {
                val change = PrepWarnings.startChange(type, item.dryGrams, item.soak, Dates.today().toString(), item.releaseMinutes)
                val id = withContext(Dispatchers.IO) { c.store.commit("Start ${change.item.name}", listOf(change)) }
                UndoBus.offer("Started ${change.item.name}", id)
            }
        },
        modifier,
    ) { Text(if (item.soak) "Start soaking" else "Start cooking beans") }
}

/**
 * The household's cooking equipment: which appliances it has and how many (a double oven is its own kind, not two ovens).
 * Prep sessions are timed around them, and with an Instant Pot the household can choose to always cook beans in it.
 * A household setting that syncs; the standard kitchen (one oven, four burners) is assumed until something is listed.
 * Used in Settings and in first-time setup.
 */
@Composable
internal fun KitchenEquipmentSetting() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val household by rememberQuery { store.household() ?: io.github.wellnoted.batchwise.core.household.Household() }
    val h = household ?: return
    fun commit(change: io.github.wellnoted.batchwise.core.state.Change) {
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            c.store.commit(change.describe(), listOf(change))
            runCatching { io.github.wellnoted.batchwise.data.SyncClient.configured(c.store)?.sync() }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Your kitchen", style = MaterialTheme.typography.titleMedium)
        Text(
            "Prep sessions are timed around what you have: a double oven bakes two things at once (put in staggered so they finish together), no more pans run than you have large burners, and one Instant Pot cooks one batch at a time.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        io.github.wellnoted.batchwise.core.cooking.ApplianceType.entries.forEach { type ->
            val n = io.github.wellnoted.batchwise.core.cooking.Appliances.count(h.appliances, type)
            Counter(type.label, type.hint.takeIf { it.isNotEmpty() }, n, 0..type.max) { commit(io.github.wellnoted.batchwise.core.state.Change.SetAppliance(type, it)) }
        }
        if (io.github.wellnoted.batchwise.core.cooking.Appliances.count(h.appliances, io.github.wellnoted.batchwise.core.cooking.ApplianceType.INSTANT_POT) > 0) {
            androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Always cook beans in the Instant Pot", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Dried beans and lentils in recipes are timed as a hands-free pressure cook (cooking times for each kind come from a built-in table), and a step that cooks them says so.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(h.instantPotBeans, { commit(io.github.wellnoted.batchwise.core.state.Change.SetInstantPotBeans(it)) })
            }
        }
    }
}

@Composable
private fun Counter(label: String, hint: String?, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        TextButton(onClick = { onChange(value - 1) }, enabled = value > range.first) { Text("\u2212") }
        Text("$value", style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { onChange(value + 1) }, enabled = value < range.last) { Text("+") }
    }
}
