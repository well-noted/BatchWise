package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.TripChanges
import io.github.wellnoted.batchwise.ui.theme.Card
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Travel mode on a member's page, the same as Settings > People > Travel in the browser. The switch takes only
 * this member out of the household's plan, shopping and cooking. Once it's on: the other members who are
 * travelling (tap to travel together, tap again to travel apart), and the guests, "Guest A" at a standard
 * 2000 kcal, someone by name (saved as a friend) or a friend brought along again. Every edit is one undoable
 * change built by core [TripChanges], the same as the browser and the assistants make.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TravelSection(personId: String) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val loaded by rememberQuery(personId) { store.household() ?: Household() }
    val h = loaded ?: return
    val p = h.person(personId)?.takeIf { it.kind == PersonKind.MEMBER } ?: return
    val tripId = p.tripId
    val trip = tripId?.let { Trips.trip(h, it) }
    var error by remember { mutableStateOf<String?>(null) }
    var addingByName by remember { mutableStateOf(false) }

    fun run(summary: String, build: () -> List<Change>) {
        scope.launch {
            error = null
            val result = withContext(Dispatchers.IO) {
                runCatching { c.store.commit(summary, build()) }
            }
            result.onSuccess { UndoBus.offer(summary, it) }.onFailure { error = it.message ?: "That didn't work." }
        }
    }

    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Travel mode", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (tripId == null) "Plan, shop and cook apart from the household, alone or with the people you travel with."
                        else "${p.name} plans, shops and cooks apart from the household. Nobody else changes.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(tripId != null, { on ->
                    if (on) run("${p.name} is travelling") { TripChanges.start(h, p.id) }
                    else run("${p.name} is home") { TripChanges.leave(h, p.id) }
                })
            }
            if (trip != null) {
                val generic = trip.guests.filter { it.kind == PersonKind.GUEST }
                if (trip.travelers.singleOrNull()?.id == p.id && trip.guests.isNotEmpty()) Text(
                    "Turning it off ends the trip." +
                        (if (generic.isNotEmpty()) " ${generic.joinToString { it.name }} ${if (generic.size == 1) "is" else "are"} removed" else "") +
                        (if (generic.isNotEmpty() && generic.size < trip.guests.size) ", and the guests you added by name stay in your friends." else if (generic.isNotEmpty()) "." else " The guests you added by name stay in your friends.") +
                        " Undo brings them back.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val companions = Trips.companions(h, p.id)
                val joinable = Trips.joinable(h, p.id)
                Text("Travelling with", style = MaterialTheme.typography.titleSmall)
                if (companions.isEmpty() && joinable.isEmpty()) Text(
                    "Nobody else has travel mode on. When they do, you can say you're travelling together.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                ) else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        companions.forEach { o -> FilterChip(true, { run("${p.name} travels apart from ${o.name}") { TripChanges.apart(h, p.id) } }, label = { Text(o.name) }) }
                        joinable.forEach { o -> FilterChip(false, { run("${p.name} travels with ${o.name}") { TripChanges.travelWith(h, p.id, o.id) } }, label = { Text(o.name) }) }
                    }
                    Text("Tap someone to travel together; tap again to travel apart.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Text("Guests", style = MaterialTheme.typography.titleSmall)
                if (trip.guests.isEmpty()) Text("Add the people you're planning for besides your party.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                trip.guests.forEach { g ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(g.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                buildList {
                                    add("${g.dailyKcal().roundToInt()} kcal" + if (g.kind == PersonKind.GUEST) " (standard)" else "")
                                    if (g.restrictions.isNotEmpty()) add(g.restrictions.joinToString { it.rule.name })
                                }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton({ run("Take ${g.name} off the trip") { TripChanges.removeGuest(h, g.id) } }) { Text("Remove") }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledTonalButton({
                        val guest = Trips.genericGuest(h, tripId!!)
                        run("Add ${guest.name} to the trip") { TripChanges.addGuest(h, tripId, guest) }
                    }) { Text("Add ${Trips.genericGuest(h, tripId!!).name}") }
                    OutlinedButton({ addingByName = true }) { Text("Add someone by name") }
                }
                val saved = h.people.filter { it.kind == PersonKind.FRIEND && it.tripId == null }
                if (saved.isNotEmpty()) {
                    Text("Or bring someone you've travelled with before:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        saved.forEach { f -> FilterChip(false, { run("Bring ${f.name} along") { TripChanges.addSaved(h, tripId!!, f.id) } }, label = { Text(f.name) }) }
                    }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (addingByName && tripId != null) GuestDialog(tripId) { addingByName = false }
}

/**
 * Someone joining a trip by name: the person form without the day plan (calories worked out from their body,
 * their allergies and diets), saved as a friend on the trip so a later trip can bring them again.
 */
@Composable
private fun GuestDialog(tripId: String, onDone: () -> Unit) {
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onDone) { Text("Cancel") }
                    Text("Add a guest to the trip", style = MaterialTheme.typography.titleMedium)
                }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Text(
                        "They're saved as a friend, so a later trip can bring them along. Use Work out calories for their calories.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    PersonEditor(
                        null, setOf(PersonSection.WHO, PersonSection.CALORIES, PersonSection.FOOD), saveLabel = "Add to the trip",
                        kind = PersonKind.FRIEND, tripId = tripId, onSaved = { onDone() },
                    )
                }
            }
        }
    }
}
