package io.github.wellnoted.batchwise.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.wellnoted.batchwise.data.Accent
import io.github.wellnoted.batchwise.data.ColorRole
import io.github.wellnoted.batchwise.data.DisplaySettings
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Builds the app's colour scheme from [DisplaySettings]: the accent's
 * palettes, then high contrast, then any colours set by hand, which always win.
 */
object Schemes {
    /**
     * [wallpaper] is the phone's dynamic scheme for this light or dark, when it
     * has one (Android 12+); without it the wallpaper accent falls back to green.
     */
    fun build(settings: DisplaySettings, dark: Boolean, wallpaper: ColorScheme? = null): ColorScheme {
        val base = when {
            settings.accent == Accent.WALLPAPER && wallpaper != null -> wallpaper
            settings.accent == Accent.CUSTOM && settings.customAccent != null -> fromSeed(settings.customAccent.toInt(), dark)
            settings.accent in setOf(Accent.GREEN, Accent.WALLPAPER, Accent.CUSTOM) -> if (dark) BrandDark else BrandLight
            else -> fromSeed(settings.accent.argb.toInt(), dark)
        }
        val contrasted = if (settings.highContrast) highContrast(base, dark) else base
        return settings.colors(dark).entries.fold(contrasted) { s, (role, argb) ->
            ColorRole.entries.firstOrNull { it.name == role }?.let { s.with(it, Color(argb.toInt())) } ?: s
        }
    }

    /** The default scheme for [dark], before high contrast or hand-set colours: what "Reset" goes back to. */
    fun defaults(settings: DisplaySettings, dark: Boolean, wallpaper: ColorScheme? = null): ColorScheme =
        build(settings.copy(lightColors = emptyMap(), darkColors = emptyMap()), dark, wallpaper)

    /**
     * A full Material scheme from one colour, the way Material You does it:
     * the seed's hue gives a strong palette for buttons, a quiet one for
     * secondary things, a neighbouring hue for the second accent, and nearly
     * grey surfaces tinted towards it. Tones follow Material 3's (40 for a
     * light theme's buttons, 80 for a dark one's, and so on).
     */
    fun fromSeed(seed: Int, dark: Boolean): ColorScheme {
        val (_, c, h) = Oklch.of(seed)
        val primary = Palette(h, min(c, 0.16))
        val secondary = Palette(h, 0.04)
        val tertiary = Palette(h + 60.0, 0.09)
        val neutral = Palette(h, 0.008)
        val variant = Palette(h, 0.018)
        return if (dark) darkColorScheme(
            primary = primary(80), onPrimary = primary(20), primaryContainer = primary(30), onPrimaryContainer = primary(90), inversePrimary = primary(40),
            secondary = secondary(80), onSecondary = secondary(20), secondaryContainer = secondary(30), onSecondaryContainer = secondary(90),
            tertiary = tertiary(80), onTertiary = tertiary(20), tertiaryContainer = tertiary(30), onTertiaryContainer = tertiary(90),
            background = neutral(6), onBackground = neutral(90), surface = neutral(6), onSurface = neutral(90),
            surfaceVariant = variant(30), onSurfaceVariant = variant(80), surfaceTint = primary(80),
            inverseSurface = neutral(90), inverseOnSurface = neutral(20),
            outline = variant(60), outlineVariant = variant(30),
            surfaceDim = neutral(6), surfaceBright = neutral(24),
            surfaceContainerLowest = neutral(4), surfaceContainerLow = neutral(10), surfaceContainer = neutral(12),
            surfaceContainerHigh = neutral(17), surfaceContainerHighest = neutral(22),
        ) else lightColorScheme(
            primary = primary(40), onPrimary = primary(100), primaryContainer = primary(90), onPrimaryContainer = primary(10), inversePrimary = primary(80),
            secondary = secondary(40), onSecondary = secondary(100), secondaryContainer = secondary(90), onSecondaryContainer = secondary(10),
            tertiary = tertiary(40), onTertiary = tertiary(100), tertiaryContainer = tertiary(90), onTertiaryContainer = tertiary(10),
            background = neutral(98), onBackground = neutral(10), surface = neutral(98), onSurface = neutral(10),
            surfaceVariant = variant(90), onSurfaceVariant = variant(30), surfaceTint = primary(40),
            inverseSurface = neutral(20), inverseOnSurface = neutral(95),
            outline = variant(50), outlineVariant = variant(80),
            surfaceDim = neutral(87), surfaceBright = neutral(98),
            surfaceContainerLowest = neutral(100), surfaceContainerLow = neutral(96), surfaceContainer = neutral(94),
            surfaceContainerHigh = neutral(92), surfaceContainerHighest = neutral(90),
        )
    }

    /**
     * Stronger contrast on top of any scheme: pure white or black behind,
     * black or white words, outlines as strong as the words, and accents
     * pushed until words on them and they on the background read at 7:1
     * (WCAG's AAA level). Cards keep a slightly different shade so they still
     * stand apart, and get outlines too ([LocalDisplay]).
     */
    fun highContrast(s: ColorScheme, dark: Boolean): ColorScheme {
        val bg = if (dark) Color.Black else Color.White
        val fg = if (dark) Color.White else Color.Black
        fun accent(c: Color) = ensureContrast(c, bg, 7.0)
        fun container(c: Color) = mix(c, bg, 0.35f)
        val primary = accent(s.primary)
        val secondary = accent(s.secondary)
        val tertiary = accent(s.tertiary)
        val error = accent(s.error)
        return s.copy(
            background = bg, onBackground = fg, surface = bg, onSurface = fg,
            surfaceVariant = if (dark) Color(0xFF1C1C1C) else Color(0xFFEDEDED), onSurfaceVariant = fg,
            surfaceDim = bg, surfaceBright = bg,
            surfaceContainerLowest = bg,
            surfaceContainerLow = if (dark) Color(0xFF0E0E0E) else Color(0xFFF7F7F7),
            surfaceContainer = if (dark) Color(0xFF141414) else Color(0xFFF2F2F2),
            surfaceContainerHigh = if (dark) Color(0xFF1C1C1C) else Color(0xFFEBEBEB),
            surfaceContainerHighest = if (dark) Color(0xFF242424) else Color(0xFFE3E3E3),
            primary = primary, onPrimary = onColor(primary), surfaceTint = primary,
            secondary = secondary, onSecondary = onColor(secondary),
            tertiary = tertiary, onTertiary = onColor(tertiary),
            error = error, onError = onColor(error),
            primaryContainer = container(s.primaryContainer), onPrimaryContainer = fg,
            secondaryContainer = container(s.secondaryContainer), onSecondaryContainer = fg,
            tertiaryContainer = container(s.tertiaryContainer), onTertiaryContainer = fg,
            errorContainer = container(s.errorContainer), onErrorContainer = fg,
            outline = fg, outlineVariant = if (dark) Color(0xFFB0B0B0) else Color(0xFF4A4A4A),
            inverseSurface = fg, inverseOnSurface = bg,
        )
    }

    /** Black or white, whichever reads better on [c]. */
    fun onColor(c: Color): Color = if (contrast(Color.Black, c) >= contrast(Color.White, c)) Color.Black else Color.White

    /** [c], moved towards black or white (away from [against]) until it reaches [ratio]. */
    fun ensureContrast(c: Color, against: Color, ratio: Double): Color {
        if (contrast(c, against) >= ratio) return c
        val target = if (luminance(against) > 0.5) Color.Black else Color.White
        var lo = 0f
        var hi = 1f
        repeat(20) {
            val mid = (lo + hi) / 2
            if (contrast(mix(c, target, mid), against) >= ratio) hi = mid else lo = mid
        }
        return mix(c, target, hi)
    }

    /** WCAG contrast ratio, from 1 (same) to 21 (black on white). */
    fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** WCAG relative luminance. */
    fun luminance(c: Color): Double {
        fun lin(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)
    }

    /** [a] moved [t] of the way to [b]. */
    fun mix(a: Color, b: Color, t: Float) = Color(
        red = a.red + (b.red - a.red) * t,
        green = a.green + (b.green - a.green) * t,
        blue = a.blue + (b.blue - a.blue) * t,
        alpha = a.alpha + (b.alpha - a.alpha) * t,
    )
}

/** Reads one [ColorRole] out of a scheme. */
operator fun ColorScheme.get(role: ColorRole): Color = when (role) {
    ColorRole.BACKGROUND -> background
    ColorRole.ON_BACKGROUND -> onBackground
    ColorRole.SURFACE -> surface
    ColorRole.ON_SURFACE -> onSurface
    ColorRole.SURFACE_VARIANT -> surfaceVariant
    ColorRole.ON_SURFACE_VARIANT -> onSurfaceVariant
    ColorRole.SURFACE_CONTAINER -> surfaceContainer
    ColorRole.SURFACE_CONTAINER_HIGH -> surfaceContainerHigh
    ColorRole.PRIMARY -> primary
    ColorRole.ON_PRIMARY -> onPrimary
    ColorRole.PRIMARY_CONTAINER -> primaryContainer
    ColorRole.ON_PRIMARY_CONTAINER -> onPrimaryContainer
    ColorRole.SECONDARY -> secondary
    ColorRole.ON_SECONDARY -> onSecondary
    ColorRole.SECONDARY_CONTAINER -> secondaryContainer
    ColorRole.ON_SECONDARY_CONTAINER -> onSecondaryContainer
    ColorRole.TERTIARY -> tertiary
    ColorRole.ON_TERTIARY -> onTertiary
    ColorRole.TERTIARY_CONTAINER -> tertiaryContainer
    ColorRole.ON_TERTIARY_CONTAINER -> onTertiaryContainer
    ColorRole.ERROR -> error
    ColorRole.ON_ERROR -> onError
    ColorRole.ERROR_CONTAINER -> errorContainer
    ColorRole.ON_ERROR_CONTAINER -> onErrorContainer
    ColorRole.OUTLINE -> outline
    ColorRole.OUTLINE_VARIANT -> outlineVariant
}

/**
 * The scheme with [role] set to [c]. Surfaces carry the related colours
 * along: a hand-set background also becomes the surface, and a card colour
 * also sets the card shades either side of it, so the change shows everywhere
 * it's meant to.
 */
fun ColorScheme.with(role: ColorRole, c: Color): ColorScheme = when (role) {
    ColorRole.BACKGROUND -> copy(background = c, surfaceDim = c, surfaceContainerLowest = c)
    ColorRole.ON_BACKGROUND -> copy(onBackground = c)
    ColorRole.SURFACE -> copy(surface = c, surfaceBright = c)
    ColorRole.ON_SURFACE -> copy(onSurface = c, inverseSurface = c)
    ColorRole.SURFACE_VARIANT -> copy(surfaceVariant = c)
    ColorRole.ON_SURFACE_VARIANT -> copy(onSurfaceVariant = c)
    ColorRole.SURFACE_CONTAINER -> copy(surfaceContainer = c, surfaceContainerLow = c)
    ColorRole.SURFACE_CONTAINER_HIGH -> copy(surfaceContainerHigh = c, surfaceContainerHighest = c)
    ColorRole.PRIMARY -> copy(primary = c, surfaceTint = c)
    ColorRole.ON_PRIMARY -> copy(onPrimary = c)
    ColorRole.PRIMARY_CONTAINER -> copy(primaryContainer = c)
    ColorRole.ON_PRIMARY_CONTAINER -> copy(onPrimaryContainer = c)
    ColorRole.SECONDARY -> copy(secondary = c)
    ColorRole.ON_SECONDARY -> copy(onSecondary = c)
    ColorRole.SECONDARY_CONTAINER -> copy(secondaryContainer = c)
    ColorRole.ON_SECONDARY_CONTAINER -> copy(onSecondaryContainer = c)
    ColorRole.TERTIARY -> copy(tertiary = c)
    ColorRole.ON_TERTIARY -> copy(onTertiary = c)
    ColorRole.TERTIARY_CONTAINER -> copy(tertiaryContainer = c)
    ColorRole.ON_TERTIARY_CONTAINER -> copy(onTertiaryContainer = c)
    ColorRole.ERROR -> copy(error = c)
    ColorRole.ON_ERROR -> copy(onError = c)
    ColorRole.ERROR_CONTAINER -> copy(errorContainer = c)
    ColorRole.ON_ERROR_CONTAINER -> copy(onErrorContainer = c)
    ColorRole.OUTLINE -> copy(outline = c)
    ColorRole.OUTLINE_VARIANT -> copy(outlineVariant = c)
}

/** "#RRGGBB" for a colour, the way the hex field shows it. */
fun Color.hex(): String = "#%06X".format(toArgb() and 0xFFFFFF)

/** A colour from "#RRGGBB", "RRGGBB", "#RGB" or "#AARRGGBB"; null when it isn't one. */
fun parseHex(text: String): Color? {
    val t = text.trim().removePrefix("#")
    if (t.any { it.lowercaseChar() !in "0123456789abcdef" }) return null
    val full = when (t.length) {
        3 -> "FF" + t.map { "$it$it" }.joinToString("")
        6 -> "FF$t"
        8 -> t
        else -> return null
    }
    return Color(full.toLong(16).toInt())
}

/**
 * One hue and colourfulness at every tone from 0 (black) to 100 (white).
 * Tone is CIE lightness, as in Material's palettes, so tone 40 of any hue is
 * as light as tone 40 of grey; colourfulness is cut back where sRGB can't show it.
 */
internal class Palette(private val hue: Double, private val chroma: Double) {
    operator fun invoke(tone: Int): Color {
        if (tone <= 0) return Color.Black
        if (tone >= 100) return Color.White
        // CIE L* to luminance, then to OKLab lightness: for a grey, L = cbrt(Y).
        val y = if (tone > 8) ((tone + 16) / 116.0).pow(3) else tone / 903.3
        val l = cbrt(y)
        var lo = 0.0
        var hi = chroma
        if (Oklch.inGamut(l, hi, hue)) return Color(Oklch.toArgb(l, hi, hue))
        repeat(18) {
            val mid = (lo + hi) / 2
            if (Oklch.inGamut(l, mid, hue)) lo = mid else hi = mid
        }
        return Color(Oklch.toArgb(l, lo, hue))
    }
}

/** The OKLCH colour space (Björn Ottosson's OKLab in polar form), hue in degrees. */
internal object Oklch {
    data class Lch(val l: Double, val c: Double, val h: Double)

    fun of(argb: Int): Lch {
        fun lin(v: Int): Double = (v / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        val r = lin(argb shr 16 and 0xFF)
        val g = lin(argb shr 8 and 0xFF)
        val b = lin(argb and 0xFF)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        val okL = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        val okA = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        val okB = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        val h = Math.toDegrees(atan2(okB, okA)).let { if (it < 0) it + 360 else it }
        return Lch(okL, sqrt(okA * okA + okB * okB), h)
    }

    /** Linear sRGB channels, which may fall outside 0..1. */
    private fun linear(l: Double, c: Double, h: Double): DoubleArray {
        val rad = h * PI / 180
        val a = c * cos(rad)
        val b = c * sin(rad)
        val l1 = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m1 = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s1 = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return doubleArrayOf(
            4.0767416621 * l1 - 3.3077115913 * m1 + 0.2309699292 * s1,
            -1.2684380046 * l1 + 2.6097574011 * m1 - 0.3413193965 * s1,
            -0.0041960863 * l1 - 0.7034186147 * m1 + 1.7076147010 * s1,
        )
    }

    fun inGamut(l: Double, c: Double, h: Double) = linear(l, c, h).all { it in -0.0001..1.0001 }

    fun toArgb(l: Double, c: Double, h: Double): Int {
        fun enc(v: Double): Int {
            val x = v.coerceIn(0.0, 1.0)
            val s = if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055
            return (s * 255).roundToInt().coerceIn(0, 255)
        }
        val (r, g, b) = linear(l, c, h).map(::enc)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
