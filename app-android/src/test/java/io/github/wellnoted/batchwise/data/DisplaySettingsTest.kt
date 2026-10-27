package io.github.wellnoted.batchwise.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class DisplaySettingsTest {
    @Test fun `nothing stored means the app as it always was`() {
        val s = DisplaySettings.load(memoryStore())
        assertEquals(ThemeMode.SYSTEM, s.theme)
        assertEquals(Accent.GREEN, s.accent)
        assertEquals(1f, s.textScale)
        assertEquals(DisplaySettings(), s)
    }

    @Test fun `settings round-trip through the store`() {
        val store = memoryStore()
        val s = DisplaySettings(
            theme = ThemeMode.DARK, accent = Accent.CUSTOM, customAccent = 0xFF3366CC, textScale = 1.3f,
            highContrast = true, boldText = true, largeTargets = true, reduceMotion = true,
        ).withColor(dark = true, ColorRole.BACKGROUND, 0xFF000000).withColor(dark = false, ColorRole.PRIMARY, 0xFF123456)
        DisplaySettings.save(store, s)
        assertEquals(s, DisplaySettings.load(store))
    }

    @Test fun `light and dark keep separate hand-set colours and reset on their own`() {
        val s = DisplaySettings()
            .withColor(dark = true, ColorRole.ON_SURFACE, 0xFFFFFFFF)
            .withColor(dark = false, ColorRole.ON_SURFACE, 0xFF000000)
        assertEquals(mapOf("ON_SURFACE" to 0xFFFFFFFF), s.colors(dark = true))
        assertEquals(mapOf("ON_SURFACE" to 0xFF000000), s.colors(dark = false))
        assertNull(s.withColor(dark = true, ColorRole.ON_SURFACE, null).darkColors["ON_SURFACE"])
        assertEquals(emptyMap(), s.resetColors(dark = false).lightColors)
        assertEquals(1, s.resetColors(dark = false).darkColors.size)
    }

    @Test fun `settings saved before the background choice get cool grey and keep hand-set colours`() {
        val store = memoryStore()
        store.setMeta("display_settings", """{"theme":"DARK","accent":"BLUE","lightColors":{},"darkColors":{"BACKGROUND":4278190080},"textScale":1.0}""")
        val s = DisplaySettings.load(store)
        assertEquals(Background.COOL_GREY, s.background)
        assertNull(s.customBackground)
        assertEquals(Accent.BLUE, s.accent)
        assertEquals(mapOf("BACKGROUND" to 4278190080L), s.darkColors)
        // Untouched settings are the new default.
        store.setMeta("display_settings", """{"theme":"SYSTEM","accent":"GREEN"}""")
        assertEquals(DisplaySettings(), DisplaySettings.load(store))
    }

    @Test fun `a picked background round-trips`() {
        val store = memoryStore()
        val s = DisplaySettings(background = Background.CUSTOM, customBackground = 0xFF1A2440)
        DisplaySettings.save(store, s)
        assertEquals(s, DisplaySettings.load(store))
    }

    @Test fun `unreadable or out-of-range values fall back safely`() {
        val store = memoryStore()
        store.setMeta("display_settings", "not json")
        assertEquals(DisplaySettings(), DisplaySettings.load(store))

        store.setMeta("display_settings", """{"textScale":9.0,"accent":"BLUE","darkColors":{"NOT_A_ROLE":1,"PRIMARY":4278190335}}""")
        val s = DisplaySettings.load(store)
        assertEquals(DisplaySettings.MAX_TEXT, s.textScale)
        assertEquals(Accent.BLUE, s.accent)
        assertEquals(mapOf("PRIMARY" to 4278190335L), s.darkColors)
    }

    @Test fun `changes show at once and are saved once after a pause`() = runTest {
        val store = memoryStore()
        val prefs = DisplayPrefs(store, backgroundScope, saveAfterMs = 400)
        val ticks = store.changes.value
        prefs.update { it.copy(textScale = 1.1f) }
        prefs.update { it.copy(textScale = 1.2f) }
        prefs.update { it.copy(textScale = 1.3f) }
        assertEquals(1.3f, prefs.settings.value.textScale)
        assertEquals(DisplaySettings(), DisplaySettings.load(store))

        advanceTimeBy(401)
        runCurrent()
        assertEquals(1.3f, DisplaySettings.load(store).textScale)
        assertEquals(ticks + 1, store.changes.value)
        assertEquals(1.3f, DisplayPrefs(store, backgroundScope).settings.value.textScale)
    }
}
