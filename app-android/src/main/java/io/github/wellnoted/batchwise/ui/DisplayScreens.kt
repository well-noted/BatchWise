package io.github.wellnoted.batchwise.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.data.Accent
import io.github.wellnoted.batchwise.data.Background
import io.github.wellnoted.batchwise.data.ColorRole
import io.github.wellnoted.batchwise.data.DisplaySettings
import io.github.wellnoted.batchwise.data.ThemeMode
import io.github.wellnoted.batchwise.ui.theme.Card
import io.github.wellnoted.batchwise.ui.theme.Schemes
import io.github.wellnoted.batchwise.ui.theme.get
import io.github.wellnoted.batchwise.ui.theme.hex
import kotlin.math.roundToInt

/** This phone's display settings and a way to change them; the change shows at once. */
@Composable
private fun displaySettings(): Pair<DisplaySettings, ((DisplaySettings) -> DisplaySettings) -> Unit> {
    val prefs = appContainer().display
    val s by prefs.settings.collectAsState()
    return s to prefs::update
}

/** Whether the app is showing its dark theme right now, from the setting or the phone. */
@Composable
private fun showingDark(): Boolean {
    val system = androidx.compose.foundation.isSystemInDarkTheme()
    return when (appContainer().display.settings.collectAsState().value.theme) {
        ThemeMode.SYSTEM -> system
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
}

@Composable
fun AppearanceScreen(onBack: () -> Unit, onAdvanced: () -> Unit) {
    val (s, update) = displaySettings()
    val hasWallpaper = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    var pickingCustom by remember { mutableStateOf(false) }
    var pickingBackground by remember { mutableStateOf(false) }
    ScreenScaffold("Appearance", onBack) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                SettingHeading("Theme")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    val modes = listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SYSTEM)
                    modes.forEachIndexed { i, m ->
                        SegmentedButton(s.theme == m, { update { it.copy(theme = m) } }, SegmentedButtonDefaults.itemShape(i, modes.size)) {
                            Text(if (m == ThemeMode.SYSTEM) "Phone" else m.label, maxLines = 1)
                        }
                    }
                }
                Text(
                    if (s.theme == ThemeMode.SYSTEM) "Light or dark as the phone is set, changing when it does." else "Always ${s.theme.label.lowercase()}, whatever the phone is set to.",
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(Modifier.padding(top = 8.dp))
                SettingHeading("Accent colour")
                Text(
                    "Buttons, highlights and tints across the app are made from it.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Accent.Swatches.forEach { a ->
                        AccentSwatch(a.label, Color(a.argb.toInt()), s.accent == a) { update { it.copy(accent = a) } }
                    }
                    AccentSwatch(Accent.CUSTOM.label, s.customAccent?.let { Color(it.toInt()) }, s.accent == Accent.CUSTOM, Icons.Default.Palette) { pickingCustom = true }
                    if (hasWallpaper) AccentSwatch(Accent.WALLPAPER.label, null, s.accent == Accent.WALLPAPER, Icons.Default.Wallpaper) { update { it.copy(accent = Accent.WALLPAPER) } }
                }
                if (s.accent == Accent.WALLPAPER) {
                    Text(
                        "Colours taken from your phone's wallpaper, changing when it does.",
                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val dark = showingDark()
                HorizontalDivider(Modifier.padding(top = 8.dp))
                SettingHeading("Background")
                Text(
                    "The page behind everything, with cards and bars a shade apart so they stand out.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Background.Presets.forEach { b ->
                        val shown = remember(b, dark) { Schemes.background(Schemes.build(DisplaySettings(), dark), DisplaySettings(background = b), dark) }
                        AccentSwatch(b.label, shown.background, s.background == b, inner = shown.surfaceContainerHigh) { update { it.copy(background = b) } }
                    }
                    val custom = s.customBackground?.let { c ->
                        Schemes.background(Schemes.build(DisplaySettings(), dark), DisplaySettings(background = Background.CUSTOM, customBackground = c), dark)
                    }
                    AccentSwatch(Background.CUSTOM.label, custom?.background, s.background == Background.CUSTOM, Icons.Default.Palette, inner = custom?.surfaceContainerHigh) { pickingBackground = true }
                }
                val handSet = s.colors(dark).keys.count { it in BackgroundRoles }
                if (handSet > 0) {
                    Text(
                        "$handSet of these colours ${if (handSet == 1) "is" else "are"} set by hand in Advanced colours for the ${if (dark) "dark" else "light"} theme, and stay as you set them.",
                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SamplePanel(Modifier.padding(16.dp))
                HorizontalDivider()
                val changed = s.colors(dark).size
                ListItem(
                    headlineContent = { Text("Advanced colours") },
                    supportingContent = {
                        Text(
                            if (changed == 0) "Set any colour by hand: background, text, buttons and more"
                            else "$changed colour${if (changed == 1) "" else "s"} set by hand for the ${if (dark) "dark" else "light"} theme",
                        )
                    },
                    modifier = Modifier.clickable(onClick = onAdvanced),
                )
            }
        }
    }
    if (pickingCustom) CustomAccentDialog(s, update) { pickingCustom = false }
    if (pickingBackground) CustomBackgroundDialog(s, update) { pickingBackground = false }
}

/** The hand-set colours that the background choice would otherwise set. */
private val BackgroundRoles = setOf(
    ColorRole.BACKGROUND, ColorRole.ON_BACKGROUND, ColorRole.SURFACE, ColorRole.ON_SURFACE,
    ColorRole.SURFACE_VARIANT, ColorRole.ON_SURFACE_VARIANT, ColorRole.SURFACE_CONTAINER, ColorRole.SURFACE_CONTAINER_HIGH,
    ColorRole.OUTLINE, ColorRole.OUTLINE_VARIANT,
).mapTo(HashSet()) { it.name }

/**
 * Any background colour, from the colour wheel, taken at once like the
 * custom accent; Cancel puts back the background there was. It starts from
 * the page showing now.
 */
@Composable
private fun CustomBackgroundDialog(s: DisplaySettings, update: ((DisplaySettings) -> DisplaySettings) -> Unit, onDone: () -> Unit) {
    val before = remember { s }
    val page = MaterialTheme.colorScheme.background
    val start = remember { s.customBackground?.let { Color(it.toInt()) } ?: page }
    fun pick(c: Color) = update { it.copy(background = Background.CUSTOM, customBackground = c.toArgb().toLong() and 0xFFFFFFFFL) }
    fun cancel() { update { it.copy(background = before.background, customBackground = before.customBackground) }; onDone() }
    AlertDialog(
        onDismissRequest = ::cancel,
        title = { Text("Custom background") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "The page, cards and bars are made from this colour. A dark colour is used as it is in the dark theme, " +
                        "a pale one in the light theme; otherwise its shade is made darker or lighter to suit.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ColorWheelPicker(start, ::pick, Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (s.customBackground == null) pick(start) else update { it.copy(background = Background.CUSTOM) }
                onDone()
            }) { Text("Done") }
        },
        dismissButton = { TextButton(onClick = ::cancel) { Text("Cancel") } },
    )
}

/**
 * Any accent colour, from the colour wheel. The app takes it while picking,
 * so the preview behind the dialog is the real thing; Cancel puts back the
 * accent there was.
 */
@Composable
private fun CustomAccentDialog(s: DisplaySettings, update: ((DisplaySettings) -> DisplaySettings) -> Unit, onDone: () -> Unit) {
    val before = remember { s }
    val start = remember { s.customAccent?.let { Color(it.toInt()) } ?: (if (s.accent in Accent.Swatches) Color(s.accent.argb.toInt()) else Color(Accent.GREEN.argb.toInt())) }
    fun cancel() { update { it.copy(accent = before.accent, customAccent = before.customAccent) }; onDone() }
    AlertDialog(
        onDismissRequest = ::cancel,
        title = { Text("Custom accent") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Buttons, highlights and tints in light and dark are made from this colour.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ColorWheelPicker(
                    start,
                    { c -> update { it.copy(accent = Accent.CUSTOM, customAccent = c.toArgb().toLong() and 0xFFFFFFFFL) } },
                    Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                update { if (it.customAccent == null) it.copy(accent = Accent.CUSTOM, customAccent = start.toArgb().toLong() and 0xFFFFFFFFL) else it.copy(accent = Accent.CUSTOM) }
                onDone()
            }) { Text("Done") }
        },
        dismissButton = { TextButton(onClick = ::cancel) { Text("Cancel") } },
    )
}

@Composable
private fun SettingHeading(text: String) =
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium)

/**
 * A round swatch with its name under it; a null [color] shows a rainbow with
 * [icon] on it. An [inner] colour shows as a smaller circle in the middle,
 * the way a card sits on a background.
 */
@Composable
private fun AccentSwatch(
    label: String,
    color: Color?,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    inner: Color? = null,
    onClick: () -> Unit,
) {
    Column(Modifier.clickable(onClick = onClick).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val ring = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant
        Box(
            Modifier.size(48.dp).border(if (selected) 3.dp else 1.dp, ring, CircleShape).padding(5.dp)
                .background(
                    color?.let { Brush.linearGradient(listOf(it, it)) }
                        ?: Brush.sweepGradient(listOf(Color(0xFFE57373), Color(0xFFFFD54F), Color(0xFF81C784), Color(0xFF64B5F6), Color(0xFFBA68C8), Color(0xFFE57373))),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (color != null && inner != null) Box(Modifier.size(22.dp).background(inner, CircleShape))
            if (selected) Icon(Icons.Default.Check, "Chosen", tint = (inner ?: color)?.let(Schemes::onColor) ?: Color.Black)
            else if (color == null && icon != null) Icon(icon, null, Modifier.size(20.dp), tint = Color.Black)
        }
        Text(label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}

/** A bit of the app in the current colours and text size, so a change can be seen at once. */
@Composable
private fun SamplePanel(modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Preview", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text("Chicken and rice bowls", style = MaterialTheme.typography.titleMedium)
            Text("Dinner · 4 portions · 35 min", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {}) { Text("Cook") }
                OutlinedButton(onClick = {}) { Text("Swap") }
                FilterChip(true, {}, label = { Text("Eaten") })
            }
        }
    }
}

/**
 * Every colour of the theme being shown, each one settable by hand with a
 * picker or a hex code and reset on its own or all together. Light and dark
 * keep separate colours, so a change here applies to the theme showing now.
 */
@Composable
fun AdvancedColorsScreen(onBack: () -> Unit) {
    val (s, update) = displaySettings()
    val dark = showingDark()
    val context = LocalContext.current
    val wallpaper = remember(dark) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (dark) androidx.compose.material3.dynamicDarkColorScheme(context) else androidx.compose.material3.dynamicLightColorScheme(context)
        } else null
    }
    val defaults = Schemes.defaults(s, dark, wallpaper)
    val set = s.colors(dark)
    var editing by remember { mutableStateOf<ColorRole?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    ScreenScaffold("Advanced colours", onBack, actions = {
        if (set.isNotEmpty()) TextButton(onClick = { confirmReset = true }) { Text("Reset all") }
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "These are the ${if (dark) "dark" else "light"} theme's colours. Switch the theme to change the other one's.",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SamplePanel(Modifier.padding(horizontal = 16.dp))
            }
            items(ColorRole.entries, key = { it.name }) { role ->
                val current = MaterialTheme.colorScheme[role]
                val mine = role.name in set
                ListItem(
                    leadingContent = { ColorDot(current) },
                    headlineContent = { Text(role.label, fontWeight = if (mine) FontWeight.SemiBold else null) },
                    supportingContent = { Text(role.where + if (mine) " · set by hand" else "") },
                    trailingContent = {
                        if (mine) TextButton(onClick = { update { it.withColor(dark, role, null) } }) { Text("Reset") }
                        else Text(current.hex(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    modifier = Modifier.clickable { editing = role },
                )
            }
        }
    }
    editing?.let { role ->
        val before = remember(role) { set[role.name] }
        ColorPickerDialog(
            title = role.label,
            initial = MaterialTheme.colorScheme[role],
            default = defaults[role],
            onChange = { c -> update { it.withColor(dark, role, c.toArgb().toLong() and 0xFFFFFFFFL) } },
            onReset = { update { it.withColor(dark, role, null) }; editing = null },
            onCancel = { update { it.withColor(dark, role, before) }; editing = null },
            onDone = { editing = null },
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset all colours?") },
            text = { Text("Every colour you set by hand for the ${if (dark) "dark" else "light"} theme goes back to the accent's and background's.") },
            confirmButton = { TextButton(onClick = { update { it.resetColors(dark) }; confirmReset = false }) { Text("Reset all") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ColorDot(c: Color) =
    Box(Modifier.size(32.dp).background(c, CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))

/**
 * Pick a colour on the colour wheel, or type its hex code. The
 * app takes each change at once, so it can be judged in place; Cancel puts
 * back what was there.
 */
@Composable
private fun ColorPickerDialog(
    title: String,
    initial: Color,
    default: Color,
    onChange: (Color) -> Unit,
    onReset: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ColorWheelPicker(initial, onChange)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ColorDot(default)
                    Text("Default ${default.hex()}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onReset) { Text("Reset") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
fun AccessibilityScreen(onBack: () -> Unit) {
    val (s, update) = displaySettings()
    ScreenScaffold("Accessibility", onBack) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                SettingHeading("Text size")
                Text(
                    "${(s.textScale * 100).roundToInt()}%, on top of the phone's own text size",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("A", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        s.textScale,
                        { v -> update { it.copy(textScale = (v * 20).roundToInt() / 20f) } },
                        Modifier.weight(1f).padding(horizontal = 12.dp),
                        valueRange = DisplaySettings.MIN_TEXT..DisplaySettings.MAX_TEXT,
                        steps = ((DisplaySettings.MAX_TEXT - DisplaySettings.MIN_TEXT) / 0.05f).roundToInt() - 1,
                    )
                    Text("A", style = MaterialTheme.typography.headlineSmall)
                }
                Card(Modifier.fillMaxWidth().padding(16.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Lentil soup with crusty bread", style = MaterialTheme.typography.titleMedium)
                        Text("Simmer the lentils until soft, then stir in the spinach.", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (s.textScale != 1f) {
                    TextButton(onClick = { update { it.copy(textScale = 1f) } }, Modifier.padding(horizontal = 8.dp)) { Text("Back to 100%") }
                }
                HorizontalDivider()
                SwitchSetting("High contrast", "Black and white behind the words, stronger colours, and outlines on cards and buttons", s.highContrast) { on -> update { it.copy(highContrast = on) } }
                HorizontalDivider()
                SwitchSetting("Bold text", "All text a step heavier", s.boldText) { on -> update { it.copy(boldText = on) } }
                HorizontalDivider()
                SwitchSetting("Bigger tap areas", "More room around buttons, switches and icons, so they're easier to hit", s.largeTargets) { on -> update { it.copy(largeTargets = on) } }
                HorizontalDivider()
                SwitchSetting("Reduce motion", "Screens and panels change at once instead of sliding or fading", s.reduceMotion) { on -> update { it.copy(reduceMotion = on) } }
            }
        }
    }
}

@Composable
private fun SwitchSetting(title: String, description: String, on: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        trailingContent = { Switch(on, onChange) },
        modifier = Modifier.clickable { onChange(!on) },
    )
}
