package io.github.wellnoted.batchwise.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.AppContainer
import io.github.wellnoted.batchwise.container
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

@Composable
fun appContainer(): AppContainer = LocalContext.current.container

/**
 * Loads [block] off the main thread and reloads whenever the store changes or
 * a key changes. Null while the first load runs.
 *
 * A store change waits for the load in progress, and changes that arrive
 * meanwhile fold into one reload (collecting a StateFlow skips the values it
 * was too busy to see). A sync applies dozens of batches in a row, and
 * restarting on each one left the cancelled loads running on, piling up.
 */
@Composable
fun <T> rememberQuery(vararg keys: Any?, block: suspend AppContainer.() -> T): State<T?> {
    val c = appContainer()
    val probe = remember { QueryTiming.probe() }
    return produceState<T?>(initialValue = null, *keys) {
        reloadOnChange(c.store.changes) { version ->
            val first = value == null
            val asked = QueryTiming.now()
            value = withContext(Dispatchers.IO) { probe.time { c.block() } }
            probe?.loaded(version, first, asked)
        }
    }
}

/** Runs [load] now and after each change to [changes], one load at a time. See [rememberQuery]. */
suspend fun reloadOnChange(changes: StateFlow<Long>, load: suspend (version: Long) -> Unit): Nothing = changes.collect { load(it) }

@Composable
fun Loading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action()
    }
}

/** A labelled bar of [value] against [target], e.g. protein grams. */
@Composable
fun MacroBar(label: String, value: Double, target: Double, unit: String, color: Color) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            val diff = value - target
            Text(
                "${value.roundToInt()} / ${target.roundToInt()} $unit" + if (target > 0) "  (${if (diff >= 0) "+" else ""}${diff.roundToInt()})" else "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(
            progress = { if (target <= 0) 0f else (value / target).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(8.dp).padding(top = 2.dp).clip(RoundedCornerShape(4.dp)),
            color = if (target > 0 && value > target * 1.1) MaterialTheme.colorScheme.error else color,
        )
    }
}

@Composable
fun Chip(text: String, color: Color = MaterialTheme.colorScheme.secondaryContainer, textColor: Color = MaterialTheme.colorScheme.onSecondaryContainer) {
    Surface(color = color, contentColor = textColor, shape = RoundedCornerShape(8.dp)) {
        Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

/**
 * Picking by pressing, as on the Shopping overview: a picked row takes the
 * highlight colour, and pressing it again lets it go. No tick boxes.
 */
@Composable
fun Modifier.pickable(picked: Boolean, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(12.dp), onToggle: () -> Unit): Modifier =
    clip(shape)
        .then(if (picked) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
        .toggleable(picked, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = { onToggle() })

/** The filled tick a picked row shows at its end. */
@Composable
fun PickedTick(picked: Boolean) {
    if (picked) androidx.compose.material3.Icon(
        androidx.compose.material.icons.Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
fun Gap(w: Int = 8) = androidx.compose.foundation.layout.Spacer(Modifier.width(w.dp))

object Dates {
    val ISO: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM")
    private val SHORT = DateTimeFormatter.ofPattern("d MMM")

    fun today(): LocalDate = LocalDate.now()
    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    fun day(d: LocalDate): String = DAY.format(d)
    fun short(d: LocalDate): String = SHORT.format(d)
    fun parse(s: String): LocalDate = LocalDate.parse(s)
    fun range(from: LocalDate, to: LocalDate) = "${short(from)} – ${short(to)}"
}

/** Members first, in household order. */
fun Household.members() = people.filter { it.kind == PersonKind.MEMBER }

/**
 * The people the person on this phone ([me]) plans for: their travelling party (members plus guests) while their
 * travel mode is on, else the members at home. Not every member: someone who is away isn't at the household's
 * table, and the household isn't at theirs. A phone with no person sees the household at home.
 */
fun Household.party(me: String?): List<Person> =
    io.github.wellnoted.batchwise.core.household.Trips.people(this, io.github.wellnoted.batchwise.core.household.Trips.scopeOf(this, me)).ifEmpty { members() }

/** The occasions on a date across every member's template, in template order. */
fun Household.occasionsOn(date: String): List<Pair<String, String>> {
    val seen = linkedMapOf<String, String>()
    members().ifEmpty { people }.forEach { p ->
        templateFor(p.id, date).occasions.forEach { o -> seen.getOrPut(o.id) { o.label } }
    }
    if (seen.isEmpty()) DayTemplate.STANDARD.occasions.forEach { seen[it.id] = it.label }
    return seen.toList()
}

fun Context.toast(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()

/** A screen with a top bar and an optional back arrow. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ScreenScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    snackbar: androidx.compose.material3.SnackbarHostState? = null,
    floating: @Composable () -> Unit = {},
    /** Show the notifications bell: the main screens do. */
    inbox: Boolean = false,
    content: @Composable (androidx.compose.foundation.layout.PaddingValues) -> Unit,
) {
    androidx.compose.material3.Scaffold(
        topBar = {
            androidx.compose.material3.TopAppBar(
                title = { Text(title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (onBack != null) androidx.compose.material3.IconButton(onClick = onBack) {
                        androidx.compose.material3.Icon(
                            androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back",
                        )
                    }
                },
                actions = { actions(); if (inbox) InboxBell() },
                // The bars' shade, like the bottom bar, a step up from the page.
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        snackbarHost = { if (snackbar != null) androidx.compose.material3.SnackbarHost(snackbar) },
        floatingActionButton = floating,
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        content = content,
    )
}

/** Undo offers shown by the app-level snackbar, so they survive navigating away from the screen that made the change. */
object UndoBus {
    /** Undoes local change [localId], or runs [undo] (off the main thread; it returns a problem to show, or null) for one the server made. */
    data class Offer(val message: String, val localId: Long, val undo: (() -> String?)? = null)

    val offers = kotlinx.coroutines.flow.MutableSharedFlow<Offer>(extraBufferCapacity = 4)

    fun offer(message: String, localId: Long?) {
        if (localId != null) offers.tryEmit(Offer(message, localId))
    }

    fun offer(message: String, undo: () -> String?) {
        offers.tryEmit(Offer(message, -1, undo))
    }
}

private val AVATAR_BACKGROUNDS = listOf(0xFFE3F5C8, 0xFFEDE3FA, 0xFFFBE0EC, 0xFFDDEFFB, 0xFFFFF0CC, 0xFFDDF5EE)

/** A person's emoji avatar in a pastel circle. */
@Composable
fun Avatar(emoji: String, size: Int = 32, modifier: Modifier = Modifier) {
    val bg = Color(AVATAR_BACKGROUNDS[(emoji.hashCode() and 0x7fffffff) % AVATAR_BACKGROUNDS.size])
    Surface(modifier.width(size.dp).height(size.dp), shape = androidx.compose.foundation.shape.CircleShape, color = bg) {
        Box(contentAlignment = Alignment.Center) {
            Text(emoji, fontSize = androidx.compose.ui.unit.TextUnit((size * 0.55f), androidx.compose.ui.unit.TextUnitType.Sp))
        }
    }
}

/** Overlapping avatars, like the attendee badges on a meal card. */
@Composable
fun AvatarStack(emojis: List<String>, size: Int = 26) {
    Box {
        emojis.forEachIndexed { i, e ->
            Avatar(e, size, Modifier.padding(start = (i * size * 0.7f).dp))
        }
    }
}


/** The server's warnings (e.g. it has no food database), from the last sync. */
@Composable
fun ServerWarnings(warnings: List<String>, modifier: Modifier = Modifier) {
    if (warnings.isEmpty()) return
    androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Your server needs attention", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
            warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer) }
        }
    }
}
