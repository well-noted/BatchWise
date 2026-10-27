package io.github.wellnoted.batchwise.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.wellnoted.batchwise.data.Accent
import io.github.wellnoted.batchwise.data.Background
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
import kotlin.test.assertTrue

class SchemesTest {
    @Test fun `the defaults are the brand green accents on the cool grey background`() {
        for ((dark, brand) in listOf(false to BrandLight, true to BrandDark)) {
            val s = Schemes.build(DisplaySettings(), dark)
            assertEquals(brand.primary, s.primary)
            assertEquals(brand.primaryContainer, s.primaryContainer)
            assertEquals(brand.tertiary, s.tertiary)
            assertSameColors(Schemes.background(brand, DisplaySettings(), dark), s)
        }
    }

    @Test fun `the dark default is a cool slate with lighter slate cards`() {
        val s = Schemes.build(DisplaySettings(), dark = true)
        assertClose(Color(0xFF1F242B), s.background, "page")
        assertClose(Color(0xFF2A3038), s.surfaceContainer, "bars and panels")
        // Cool: more blue than red.
        assertTrue(s.background.blue > s.background.red && s.surfaceContainerHigh.blue > s.surfaceContainerHigh.red)
    }

    @Test fun `the light default is a cool light grey with white cards`() {
        val s = Schemes.build(DisplaySettings(), dark = false)
        assertTrue(Schemes.tone(s.background) in 92.0..96.0, s.background.hex())
        assertTrue(s.background.blue > s.background.red, s.background.hex())
        assertEquals(Color.White, s.surfaceContainerHigh)
        assertEquals(Color.White, s.surfaceContainerHighest)
    }

    @Test fun `wallpaper accent uses the phone's scheme, or green without one`() {
        val wallpaper = BrandDark.copy(primary = Color(0xFF884400))
        val s = DisplaySettings(accent = Accent.WALLPAPER)
        assertEquals(wallpaper.primary, Schemes.build(s, dark = true, wallpaper = wallpaper).primary)
        assertEquals(BrandDark.primary, Schemes.build(s, dark = true, wallpaper = null).primary)
        // Green stays green even on a phone that has wallpaper colours.
        assertEquals(BrandDark.primary, Schemes.build(DisplaySettings(), dark = true, wallpaper = wallpaper).primary)
        // The background choice still sets the page.
        assertEquals(Schemes.build(DisplaySettings(), dark = true).background, Schemes.build(s, dark = true, wallpaper = wallpaper).background)
    }

    @Test fun `every background climbs in clear steps from the page to the cards`() {
        for (b in Background.entries) for (dark in listOf(false, true)) for (custom in customs(b)) {
            val s = Schemes.build(DisplaySettings(background = b, customBackground = custom), dark)
            val what = "$b ${custom?.let { Color(it.toInt()).hex() } ?: ""} dark=$dark"
            // Each step is as far or further from the page than the one before.
            val steps = listOf(s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest)
                .map { Schemes.contrast(s.background, it) }
            steps.zipWithNext().forEach { (a, c) -> assertTrue(c >= a - 1e-9, "$what steps $steps") }
            assertTrue(Schemes.contrast(s.background, s.surfaceContainer) >= 1.1, "$what bars ${s.surfaceContainer.hex()} on ${s.background.hex()}")
            assertTrue(Schemes.contrast(s.background, s.surfaceContainerHigh) >= 1.12, "$what cards ${s.surfaceContainerHigh.hex()} on ${s.background.hex()}")
            assertEquals(s.background, s.surface, "$what lists sit on the page")
            // Dark goes lighter, light's grey pages get whiter cards.
            if (dark) assertTrue(Schemes.luminance(s.surfaceContainerHigh) > Schemes.luminance(s.background), what)
        }
    }

    @Test fun `words, secondary words and outlines read on every background surface`() {
        for (b in Background.entries) for (dark in listOf(false, true)) for (custom in customs(b)) for (accent in listOf(Accent.GREEN, Accent.PINK)) {
            val s = Schemes.build(DisplaySettings(accent = accent, background = b, customBackground = custom), dark)
            val what = "$b ${custom?.let { Color(it.toInt()).hex() } ?: ""} $accent dark=$dark"
            val surfaces = listOf(s.background, s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest, s.surfaceVariant)
            for (bg in surfaces) {
                assertTrue(Schemes.contrast(bg, s.onSurface) >= 7.0, "$what text on ${bg.hex()}")
                assertTrue(Schemes.contrast(bg, s.onSurfaceVariant) >= 4.5, "$what secondary text on ${bg.hex()}")
                assertTrue(Schemes.contrast(bg, s.primary) >= 3.0, "$what accent on ${bg.hex()}")
            }
            assertEquals(s.onSurface, s.onBackground)
            assertTrue(Schemes.contrast(s.background, s.outline) >= 3.0, "$what outline")
            assertTrue(Schemes.contrast(s.surfaceContainerHighest, s.outline) >= 3.0, "$what outline on cards")
            assertTrue(Schemes.contrast(s.background, s.outlineVariant) >= 1.3, "$what dividers")
            assertEquals(dark, Schemes.luminance(s.background) < 0.2, "$what the right way round")
        }
    }

    @Test fun `presets differ, and black is true black and plain white`() {
        val darkPages = Background.Presets.map { Schemes.build(DisplaySettings(background = it), dark = true).background }
        assertEquals(darkPages.size, darkPages.toSet().size)
        assertEquals(Color.Black, Schemes.build(DisplaySettings(background = Background.BLACK), dark = true).background)
        assertEquals(Color.White, Schemes.build(DisplaySettings(background = Background.BLACK), dark = false).background)
        val warm = Schemes.build(DisplaySettings(background = Background.WARM_GREY), dark = true).background
        assertTrue(warm.red > warm.blue, warm.hex())
        val blue = Schemes.build(DisplaySettings(background = Background.DEEP_BLUE), dark = true).background
        assertTrue(blue.blue - blue.red > 0.05f, blue.hex())
    }

    @Test fun `a custom background builds both themes from the one colour`() {
        val navy = 0xFF1A2440L
        val s = DisplaySettings(background = Background.CUSTOM, customBackground = navy)
        val dark = Schemes.build(s, dark = true)
        assertEquals(Color(navy.toInt()), dark.background, "dark enough: used as picked")
        assertTrue(hueDistance(hue(dark.surfaceContainerHigh), hue(Color(navy.toInt()))) < 20, dark.surfaceContainerHigh.hex())
        val light = Schemes.build(s, dark = false)
        assertTrue(Schemes.tone(light.background) > 88, "too dark for light: its shade on a pale page ${light.background.hex()}")
        assertTrue(hueDistance(hue(light.background), hue(Color(navy.toInt()))) < 25, light.background.hex())
        // Custom before any colour was picked is the default cool grey.
        assertSameColors(Schemes.build(DisplaySettings(), dark = true), Schemes.build(DisplaySettings(background = Background.CUSTOM), dark = true))
    }

    @Test fun `high contrast keeps the background but wins for words and accents`() {
        for (b in Background.Presets) for (dark in listOf(false, true)) {
            val plain = Schemes.build(DisplaySettings(background = b), dark)
            val s = Schemes.build(DisplaySettings(background = b, highContrast = true), dark)
            assertEquals(if (dark) Color.White else Color.Black, s.onSurface)
            assertEquals(plain.background, s.background, "$b dark=$dark: already reads, so it stays")
            assertNotEquals(s.background, s.surfaceContainerHigh, "$b cards still stand apart")
            listOf(s.background, s.surfaceContainerHighest).forEach { bg -> assertTrue(Schemes.contrast(bg, s.primary) >= 7.0, "$b dark=$dark ${bg.hex()}") }
        }
        // On a custom page as light as dark allows, the cards are darkened until white words read at 7:1.
        val s = Schemes.build(DisplaySettings(background = Background.CUSTOM, customBackground = 0xFF46484C, highContrast = true), dark = true)
        listOf(s.background, s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest)
            .forEach { assertTrue(Schemes.contrast(it, Color.White) >= 7.0, it.hex()) }
        assertNotEquals(s.background, s.surfaceContainerHigh)
    }

    @Test fun `hand-set colours win over the background`() {
        val s = DisplaySettings(background = Background.DEEP_BLUE)
            .withColor(dark = true, ColorRole.BACKGROUND, 0xFF101010)
            .withColor(dark = true, ColorRole.SURFACE_CONTAINER_HIGH, 0xFF303030)
        val dark = Schemes.build(s, dark = true)
        assertEquals(Color(0xFF101010), dark.background)
        assertEquals(Color(0xFF303030), dark.surfaceContainerHigh)
        assertEquals(Schemes.build(DisplaySettings(background = Background.DEEP_BLUE), dark = true).surfaceContainer, dark.surfaceContainer)
        assertEquals(Color(0xFF101010), Schemes.build(s.copy(highContrast = true), dark = true).background)
    }

    /** No custom colour for a preset; a few kinds of picked colour for Custom, including none yet. */
    private fun customs(b: Background): List<Long?> =
        if (b != Background.CUSTOM) listOf(null)
        else listOf(null, 0xFF1A2440, 0xFF000000, 0xFFFFFFFF, 0xFFFF0000, 0xFF808080, 0xFFF4EBDD, 0xFF2E1A12, 0xFFFFFF00, 0xFF3A4450, 0xFF46484C)

    private fun assertSameColors(a: androidx.compose.material3.ColorScheme, b: androidx.compose.material3.ColorScheme) {
        for (role in ColorRole.entries) assertEquals(a[role], b[role], role.name)
        assertEquals(a.surfaceContainerLowest, b.surfaceContainerLowest)
        assertEquals(a.surfaceContainerLow, b.surfaceContainerLow)
        assertEquals(a.surfaceContainerHighest, b.surfaceContainerHighest)
    }

    private fun assertClose(expected: Color, actual: Color, what: String) {
        val d = maxOf(abs(expected.red - actual.red), abs(expected.green - actual.green), abs(expected.blue - actual.blue))
        assertTrue(d <= 4f / 255, "$what: ${actual.hex()}, wanted about ${expected.hex()}")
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
        assertEquals(BrandLight.primary, Schemes.build(DisplaySettings(accent = Accent.CUSTOM), dark = false).primary)
    }

    @Test fun `high contrast reaches 7 to 1 for words and accents in light and dark`() {
        for (accent in Accent.Swatches) for (dark in listOf(false, true)) {
            val s = Schemes.build(DisplaySettings(accent = accent, background = Background.BLACK, highContrast = true), dark)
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
