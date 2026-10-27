package io.github.wellnoted.batchwise.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.wellnoted.batchwise.data.Accent
import io.github.wellnoted.batchwise.data.ColorRole
import io.github.wellnoted.batchwise.data.DisplaySettings
import io.github.wellnoted.batchwise.ui.theme.BrandDark
import io.github.wellnoted.batchwise.ui.theme.BrandLight
import io.github.wellnoted.batchwise.ui.theme.Schemes
import io.github.wellnoted.batchwise.ui.theme.get
import io.github.wellnoted.batchwise.ui.theme.hex
import io.github.wellnoted.batchwise.ui.theme.parseHex
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SchemesTest {
    @Test fun `the defaults are the brand green schemes, unchanged`() {
        assertSame(BrandLight, Schemes.build(DisplaySettings(), dark = false))
        assertSame(BrandDark, Schemes.build(DisplaySettings(), dark = true))
    }

    @Test fun `wallpaper accent uses the phone's scheme, or green without one`() {
        val wallpaper = BrandDark.copy(primary = Color(0xFF884400))
        val s = DisplaySettings(accent = Accent.WALLPAPER)
        assertSame(wallpaper, Schemes.build(s, dark = true, wallpaper = wallpaper))
        assertSame(BrandDark, Schemes.build(s, dark = true, wallpaper = null))
        // Green stays green even on a phone that has wallpaper colours.
        assertSame(BrandDark, Schemes.build(DisplaySettings(), dark = true, wallpaper = wallpaper))
    }

    @Test fun `an accent carries through primary, secondary and tertiary in its hue`() {
        for (accent in Accent.Swatches - Accent.GREEN) for (dark in listOf(false, true)) {
            val s = Schemes.build(DisplaySettings(accent = accent), dark)
            val seedHue = hue(Color(accent.argb.toInt()))
            assertTrue(hueDistance(hue(s.primary), seedHue) < 25, "$accent primary hue")
            assertTrue(hueDistance(hue(s.primaryContainer), seedHue) < 30, "$accent container hue")
            // Words on each accent and container read, and the theme is the right way round.
            listOf(
                s.primary to s.onPrimary, s.primaryContainer to s.onPrimaryContainer,
                s.secondary to s.onSecondary, s.secondaryContainer to s.onSecondaryContainer,
                s.tertiary to s.onTertiary, s.tertiaryContainer to s.onTertiaryContainer,
                s.background to s.onBackground, s.surfaceContainer to s.onSurface,
            ).forEach { (bg, fg) -> assertTrue(Schemes.contrast(bg, fg) >= 4.5, "$accent dark=$dark ${bg.hex()} / ${fg.hex()}") }
            assertEquals(dark, Schemes.luminance(s.background) < 0.2, "$accent dark=$dark background")
        }
    }

    @Test fun `a custom accent builds the whole scheme from the picked colour`() {
        val picked = 0xFFB0306AL
        val s = DisplaySettings(accent = Accent.CUSTOM, customAccent = picked)
        for (dark in listOf(false, true)) {
            val scheme = Schemes.build(s, dark)
            assertEquals(Schemes.fromSeed(picked.toInt(), dark).primary, scheme.primary)
            assertTrue(hueDistance(hue(scheme.primary), hue(Color(picked.toInt()))) < 25)
            assertTrue(Schemes.contrast(scheme.primary, scheme.onPrimary) >= 4.5)
            assertTrue(Schemes.contrast(scheme.primaryContainer, scheme.onPrimaryContainer) >= 4.5)
        }
        // Custom chosen before any colour was picked is plain green.
        assertSame(BrandLight, Schemes.build(DisplaySettings(accent = Accent.CUSTOM), dark = false))
    }

    @Test fun `high contrast reaches 7 to 1 for words and accents in light and dark`() {
        for (accent in Accent.Swatches) for (dark in listOf(false, true)) {
            val s = Schemes.build(DisplaySettings(accent = accent, highContrast = true), dark)
            assertEquals(if (dark) Color.Black else Color.White, s.background)
            listOf(
                s.background to s.onBackground, s.surface to s.onSurface, s.surface to s.onSurfaceVariant,
                s.background to s.primary, s.primary to s.onPrimary, s.background to s.error,
                s.primaryContainer to s.onPrimaryContainer, s.surfaceContainerHighest to s.onSurface,
            ).forEach { (bg, fg) -> assertTrue(Schemes.contrast(bg, fg) >= 7.0, "$accent dark=$dark ${bg.hex()} / ${fg.hex()}") }
            assertTrue(Schemes.contrast(s.background, s.outline) >= 7.0)
            assertNotEquals(s.background, s.surfaceContainerHigh, "cards still stand apart")
        }
    }

    @Test fun `hand-set colours win over the accent and high contrast, only in their theme`() {
        val pink = 0xFFFF00AAL
        val s = DisplaySettings(accent = Accent.BLUE, highContrast = true)
            .withColor(dark = true, ColorRole.PRIMARY, pink)
            .withColor(dark = true, ColorRole.BACKGROUND, 0xFF202020)
        val dark = Schemes.build(s, dark = true)
        assertEquals(Color(pink.toInt()), dark.primary)
        assertEquals(Color(pink.toInt()), dark.surfaceTint)
        assertEquals(Color(0xFF202020), dark[ColorRole.BACKGROUND])
        assertNotEquals(Color(pink.toInt()), Schemes.build(s, dark = false).primary)
        assertEquals(Schemes.build(s.resetColors(dark = true), dark = true).primary, Schemes.defaults(s, dark = true).primary)
    }

    @Test fun `every role reads back what was set`() {
        val c = Color(0xFF13579B)
        for (role in ColorRole.entries) {
            val s = Schemes.build(DisplaySettings().withColor(false, role, c.toArgb().toLong() and 0xFFFFFFFFL), dark = false)
            assertEquals(c, s[role], role.name)
        }
    }

    @Test fun `hex codes`() {
        assertEquals("#1F8A4C", Color(0xFF1F8A4C).hex())
        assertEquals(Color(0xFF1F8A4C), parseHex("#1f8a4c"))
        assertEquals(Color(0xFF1F8A4C), parseHex(" 1F8A4C "))
        assertEquals(Color(0xFFFFAA00), parseHex("#fa0"))
        assertEquals(Color(0x801F8A4C), parseHex("801F8A4C"))
        assertNull(parseHex("#12345"))
        assertNull(parseHex("green"))
    }

    private fun hue(c: Color): Double {
        val r = c.red.toDouble(); val g = c.green.toDouble(); val b = c.blue.toDouble()
        val max = maxOf(r, g, b); val min = minOf(r, g, b); val d = max - min
        if (d < 1e-6) return 0.0
        val h = when (max) {
            r -> ((g - b) / d).mod(6.0)
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        }
        return h * 60
    }

    private fun hueDistance(a: Double, b: Double) = abs(a - b).let { if (it > 180) 360 - it else it }
}
