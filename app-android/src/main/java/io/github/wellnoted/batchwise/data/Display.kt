package io.github.wellnoted.batchwise.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Light, dark, or whatever the phone is set to. */
enum class ThemeMode(val label: String) { SYSTEM("Follow the phone"), LIGHT("Light"), DARK("Dark") }

/**
 * The colour the app's buttons, highlights and tints are built from.
 * [GREEN] is the BatchWise green the app has always had. [WALLPAPER] takes
 * the phone's wallpaper colours (Android 12 and later), and falls back to
 * green on older phones. [CUSTOM] is any colour, picked on a colour wheel
 * ([DisplaySettings.customAccent]).
 */
enum class Accent(val label: String, val argb: Long) {
    GREEN("Green", 0xFF1F8A4C),
    WALLPAPER("Phone wallpaper", 0),
    TEAL("Teal", 0xFF00897B),
    BLUE("Blue", 0xFF3A6EA5),
    PURPLE("Purple", 0xFF7E57C2),
    PINK("Pink", 0xFFC2185B),
    ORANGE("Orange", 0xFFE07A1F),
    CUSTOM("Custom", 0),
    ;

    companion object {
        /** The fixed colours, shown as swatches before Custom and the wallpaper. */
        val Swatches = entries.filter { it != WALLPAPER && it != CUSTOM }
    }
}

/**
 * One colour of the app someone can set by hand on the Advanced colours
 * page. Names say where the colour shows, not Material's names for it.
 */
enum class ColorRole(val label: String, val where: String) {
    BACKGROUND("Background", "Behind every screen"),
    ON_BACKGROUND("Text on background", "Words straight on the background"),
    SURFACE("Surface", "Bars, sheets and menus"),
    ON_SURFACE("Text", "Most words in the app"),
    SURFACE_VARIANT("Muted surface", "Placeholders and quiet areas"),
    ON_SURFACE_VARIANT("Secondary text", "Hints, dates and small print"),
    SURFACE_CONTAINER("Card background", "Cards and list panels"),
    SURFACE_CONTAINER_HIGH("Raised card background", "Cards that stand out more"),
    PRIMARY("Main accent", "Buttons, links and switches"),
    ON_PRIMARY("Text on main accent", "Words on buttons"),
    PRIMARY_CONTAINER("Highlight", "Selected and highlighted areas"),
    ON_PRIMARY_CONTAINER("Text on highlight", "Words on highlighted areas"),
    SECONDARY("Soft accent", "Quieter buttons and marks"),
    ON_SECONDARY("Text on soft accent", "Words on quieter buttons"),
    SECONDARY_CONTAINER("Soft highlight", "Chips and notices"),
    ON_SECONDARY_CONTAINER("Text on soft highlight", "Words on chips and notices"),
    TERTIARY("Second accent", "Extra marks and badges"),
    ON_TERTIARY("Text on second accent", "Words on those marks"),
    TERTIARY_CONTAINER("Second highlight", "Tips and suggestions"),
    ON_TERTIARY_CONTAINER("Text on second highlight", "Words on tips"),
    ERROR("Warnings", "Errors and things to check"),
    ON_ERROR("Text on warnings", "Words on warning buttons"),
    ERROR_CONTAINER("Warning area", "Warning boxes"),
    ON_ERROR_CONTAINER("Text on warning area", "Words in warning boxes"),
    OUTLINE("Outlines", "Borders of fields and buttons"),
    OUTLINE_VARIANT("Dividers", "Lines between items"),
}

/**
 * How the app looks on this phone: theme, accent, colours set by hand, and
 * the accessibility options. Per phone, never synced: someone's large text
 * shouldn't follow the household onto everyone else's phone.
 *
 * The defaults are what the app looked like before any of this existed.
 */
@Serializable
data class DisplaySettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val accent: Accent = Accent.GREEN,
    /** The colour picked for [Accent.CUSTOM], as ARGB; kept when another accent is chosen, so going back finds it. */
    val customAccent: Long? = null,
    /** Colours set by hand for the light theme, by [ColorRole] name, as ARGB. */
    val lightColors: Map<String, Long> = emptyMap(),
    /** The same for the dark theme. */
    val darkColors: Map<String, Long> = emptyMap(),
    /** Multiplies the phone's own font size. */
    val textScale: Float = 1f,
    val highContrast: Boolean = false,
    val boldText: Boolean = false,
    /** Bigger tap areas around buttons, switches and icons. */
    val largeTargets: Boolean = false,
    /** Animations finish at once. */
    val reduceMotion: Boolean = false,
) {
    fun colors(dark: Boolean): Map<String, Long> = if (dark) darkColors else lightColors

    /** The hand-set colours with [role] set to [argb], or back to the default when null. */
    fun withColor(dark: Boolean, role: ColorRole, argb: Long?): DisplaySettings {
        val next = colors(dark).let { if (argb == null) it - role.name else it + (role.name to argb) }
        return if (dark) copy(darkColors = next) else copy(lightColors = next)
    }

    fun resetColors(dark: Boolean): DisplaySettings = if (dark) copy(darkColors = emptyMap()) else copy(lightColors = emptyMap())

    companion object {
        const val MIN_TEXT = 0.85f
        const val MAX_TEXT = 1.6f

        private const val META = "display_settings"

        /** What's stored, or the defaults when nothing is or it can't be read. */
        fun load(store: Store): DisplaySettings =
            store.meta(META)?.takeIf { it.isNotBlank() }
                ?.let { runCatching { AppJson.decodeFromString(serializer(), it) }.getOrNull() }
                ?.normalized()
                ?: DisplaySettings()

        fun save(store: Store, settings: DisplaySettings) = store.setMeta(META, AppJson.encodeToString(serializer(), settings.normalized()))

        /** Keeps the text size in range and drops colours for roles this version doesn't know. */
        private fun DisplaySettings.normalized(): DisplaySettings {
            val known = ColorRole.entries.mapTo(HashSet()) { it.name }
            return copy(
                textScale = textScale.takeIf { it.isFinite() }?.coerceIn(MIN_TEXT, MAX_TEXT) ?: 1f,
                lightColors = lightColors.filterKeys(known::contains),
                darkColors = darkColors.filterKeys(known::contains),
            )
        }
    }
}

/**
 * This phone's [DisplaySettings] while the app runs. A change shows at once
 * and is saved a moment later, so dragging the text size slider writes once
 * at the end rather than on every step.
 */
class DisplayPrefs(private val store: Store, private val scope: CoroutineScope, private val saveAfterMs: Long = 400) {
    private val _settings = MutableStateFlow(DisplaySettings.load(store))
    val settings: StateFlow<DisplaySettings> = _settings.asStateFlow()

    private var pending: Job? = null

    @Synchronized
    fun update(change: (DisplaySettings) -> DisplaySettings) {
        val next = change(_settings.value)
        if (next == _settings.value) return
        _settings.value = next
        pending?.cancel()
        pending = scope.launch {
            delay(saveAfterMs)
            DisplaySettings.save(store, _settings.value)
        }
    }
}
