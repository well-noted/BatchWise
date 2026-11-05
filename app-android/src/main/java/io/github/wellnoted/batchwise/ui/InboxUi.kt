package io.github.wellnoted.batchwise.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Balance
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Grain
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.wellnoted.batchwise.data.Inbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---- Section cards: the look Shopping's aisles and the overview use ----

/** Rows inside a [SectionCard] sit on the card, not on their own background. */
@Composable
internal fun cardRowColors(): ListItemColors = ListItemDefaults.colors(containerColor = Color.Transparent)

/** A titled, rounded block of rows, as on the Shopping screens. [action] sits at the title's end ("See all"). */
@Composable
internal fun SectionCard(
    title: String?,
    modifier: Modifier = Modifier,
    note: String? = null,
    action: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Card(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            if (title != null) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).padding(vertical = 4.dp), style = MaterialTheme.typography.titleMedium)
                action?.invoke()
            }
            note?.let { Text(it, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            content()
        }
    }
}

// ---- Jumping to an item and flashing it ----

/** A cooking session to return to: its recipes and, for a prep session, its dates. */
data class CookTarget(val recipeIds: List<String>, val from: String?, val to: String?)

/** Where a tapped notice wants to land. The screen it opens takes it ([take]) and highlights the item. */
object FocusBus {
    val pending = MutableStateFlow<Inbox.Target?>(null)
    /** Set by a tap on a phone notification: open the panel. */
    val openInbox = MutableStateFlow(false)
    /** Set by a tap on a kitchen-timer notification: show the running timers. */
    val openTimers = MutableStateFlow(false)
    /** Set by a tap on a cooking notification: go back into Cooking Mode for it. */
    val openCook = MutableStateFlow<CookTarget?>(null)

    fun request(t: Inbox.Target) { pending.value = t }

    /** The pending target when it's one [accept] takes, cleared so it lands once. */
    fun <T : Inbox.Target> take(accept: (Inbox.Target) -> T?): T? {
        val t = pending.value ?: return null
        val mine = accept(t) ?: return null
        pending.value = null
        return mine
    }
}

/** A highlight that pulses twice around whatever it's on while [on] turns true. */
@Composable
internal fun Modifier.flash(on: Boolean, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(12.dp)): Modifier {
    val a = remember { Animatable(0f) }
    LaunchedEffect(on) {
        if (on) repeat(3) {
            a.animateTo(1f, tween(220))
            a.animateTo(0.15f, tween(380))
        }
        a.animateTo(0f, tween(300))
    }
    val color = MaterialTheme.colorScheme.primary
    return if (a.value == 0f) this
    else this.border(2.dp, color.copy(alpha = a.value), shape).background(color.copy(alpha = 0.18f * a.value), shape)
}

/**
 * Scrolls [state] to the first item whose key matches [match], once the list
 * has laid out, then flashes it via [onFlash] (cleared after the pulses).
 */
internal suspend fun scrollAndFlash(state: LazyListState, keys: () -> List<Any>, match: (Any) -> Boolean, onFlash: (Any?) -> Unit) {
    snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
    val ks = keys()
    val i = ks.indexOfFirst(match)
    if (i < 0) return
    state.animateScrollToItem((i - 1).coerceAtLeast(0))
    onFlash(ks[i])
    delay(2_200)
    onFlash(null)
}

/** Records the keys a LazyColumn adds, in order, so a focus target can find its index. */
internal class KeyOrder {
    val keys = mutableListOf<Any>()
    fun reset() = keys.clear()
    fun add(k: Any): Any { keys += k; return k }
}

// ---- The bell and the panel ----

/** Opens the notifications panel; provided by the app around the main screens. */
val LocalOpenInbox = compositionLocalOf<(() -> Unit)?> { null }

/** The bell with an unread count, for the top bar of the main screens. */
@Composable
internal fun InboxBell() {
    val open = LocalOpenInbox.current ?: return
    val unread by rememberQuery { io.github.wellnoted.batchwise.data.Inbox.unreadCount(store, catalog, Dates.today().toString()) }
    IconButton(onClick = open) {
        val n = unread ?: 0
        BadgedBox(badge = { if (n > 0) Badge { Text(if (n > 99) "99+" else "$n") } }) {
            Icon(Icons.Outlined.Notifications, if (n > 0) "Notifications, $n unread" else "Notifications")
        }
    }
}

private fun Inbox.Kind.icon(): ImageVector = when (this) {
    Inbox.Kind.THAW -> Icons.Outlined.AcUnit
    Inbox.Kind.BATCH -> Icons.Outlined.Science
    Inbox.Kind.PREP -> Icons.Outlined.Grain
    Inbox.Kind.CHECK -> Icons.Outlined.FactCheck
    Inbox.Kind.NAME -> Icons.Outlined.Label
    Inbox.Kind.PROPOSAL -> Icons.Outlined.FactCheck
    Inbox.Kind.CALORIES -> Icons.Outlined.Balance
}

/** Everything the kitchen wants from you. Tapping one marks it read and goes to it. */
@Composable
fun InboxScreen(onBack: () -> Unit, onOpen: (Inbox.Target) -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val data by rememberQuery { Inbox.notices(store, catalog, Dates.today().toString()) to Inbox.read(store) }
    var prep by remember { mutableStateOf<Inbox.Target.Prep?>(null) }
    prep?.let { PrepSheet(it.item, onDismiss = { prep = null }, onStarted = { id -> prep = null; onOpen(Inbox.Target.Batch(id)) }) }
    ScreenScaffold(
        "Notifications", onBack,
        actions = {
            val d = data
            if (d != null && d.first.any { it.id !in d.second }) TextButton(onClick = {
                scope.launch(Dispatchers.IO) { Inbox.markRead(c.store, d.first.map { it.id }, d.first.map { it.id }) }
            }) { Text("Mark all read") }
        },
    ) { pad ->
        val (notices, read) = data ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (notices.isEmpty()) return@ScreenScaffold EmptyState("All caught up", "Thawing, ferments, quick checks and things to name show up here.", Modifier.padding(pad))
        val unread = notices.filter { it.id !in read }
        val earlier = notices.filter { it.id in read }
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
            item { RemindMeRow() }
            listOf("New" to unread, "Earlier" to earlier).forEach { (title, list) ->
                if (list.isNotEmpty()) item(key = title) {
                    SectionCard(title) {
                        Inbox.grouped(list).forEachIndexed { i, entry ->
                            if (i > 0) HorizontalDivider(Modifier.padding(start = 64.dp))
                            fun open(n: Inbox.Notice) {
                                scope.launch {
                                    withContext(Dispatchers.IO) { Inbox.markRead(c.store, listOf(n.id), notices.map { it.id }) }
                                    // Prep opens its sheet here; the rest go to their screen.
                                    (n.target as? Inbox.Target.Prep)?.let { prep = it } ?: onOpen(n.target)
                                }
                            }
                            when (entry) {
                                is Inbox.Entry.Single -> NoticeRow(entry.notice, unread = entry.notice.id !in read, onDismiss = { scope.launch(Dispatchers.IO) { Inbox.dismiss(c.store, entry.notice.id) } }) { open(entry.notice) }
                                is Inbox.Entry.Group -> NoticeGroup(entry, read, onDismiss = { n -> scope.launch(Dispatchers.IO) { Inbox.dismiss(c.store, n.id) } }, onOpen = ::open)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A parent line ("Quick check", with how many) and each of its notices beneath, indented. */
@Composable
private fun NoticeGroup(g: Inbox.Entry.Group, read: Set<String>, onDismiss: (Inbox.Notice) -> Unit, onOpen: (Inbox.Notice) -> Unit) {
    val anyUnread = g.children.any { it.id !in read }
    Column {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(Modifier.size(40.dp), shape = RoundedCornerShape(10.dp), color = if (anyUnread) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest) {
                Box(contentAlignment = Alignment.Center) { Icon(g.kind.icon(), null, tint = if (anyUnread) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text("${g.title} · ${g.children.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = if (anyUnread) FontWeight.SemiBold else FontWeight.Normal)
        }
        g.children.forEach { n ->
            Box(Modifier.padding(start = 52.dp)) { NoticeRow(n, unread = n.id !in read, onDismiss = { onDismiss(n) }) { onOpen(n) } }
        }
    }
}

@Composable
private fun NoticeRow(n: Inbox.Notice, unread: Boolean, onDismiss: () -> Unit = {}, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(Modifier.size(40.dp), shape = RoundedCornerShape(10.dp), color = if (unread) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest) {
            Box(contentAlignment = Alignment.Center) { Icon(n.kind.icon(), null, tint = if (unread) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Column(Modifier.weight(1f)) {
            Text(n.title, style = MaterialTheme.typography.titleSmall, fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2)
            Text(n.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
            // Personal notices say whose; the household's don't need to.
            n.personName?.let { Text("For $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            // A proposal is decided right here; tapping the rest of the row shows its changes.
            (n.target as? Inbox.Target.Proposal)?.let { t -> ProposalButtons(t.id, n.body.substringBefore(" · from "), Modifier.padding(top = 6.dp)) }
            // Prep starts with one tap on the row's button; the row itself opens the sheet to change it.
            (n.target as? Inbox.Target.Prep)?.let { t -> PrepStartButton(t.item, Modifier.padding(top = 6.dp)) }
        }
        if (unread) Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        if (n.dismissable) TextButton(onClick = onDismiss) { Text("Not now") }
        else Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Offers phone notifications too (Android 13+ asks once). */
@Composable
private fun RemindMeRow() {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) TextButton(onClick = { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }, Modifier.padding(horizontal = 8.dp)) {
        Text("Also send these as phone notifications")
    }
}
