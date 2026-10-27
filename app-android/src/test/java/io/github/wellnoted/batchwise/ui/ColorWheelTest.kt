package io.github.wellnoted.batchwise.ui

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ColorWheelTest {
    @Test fun `hue goes clockwise from red at the right, strength from the middle out`() {
        assertEquals(0f to 1f, ColorWheel.pick(100f, 0f, 100f))
        // Screen y points down, so straight down is a quarter turn clockwise: yellow-green.
        assertClose(90f, ColorWheel.pick(0f, 50f, 100f).first)
        assertClose(0.5f, ColorWheel.pick(0f, 50f, 100f).second)
        assertClose(180f, ColorWheel.pick(-30f, 0f, 100f).first)
        assertClose(270f, ColorWheel.pick(0f, -10f, 100f).first)
        assertEquals(0f, ColorWheel.pick(0f, 0f, 100f).second)
        assertEquals(1f, ColorWheel.pick(300f, 300f, 100f).second, "past the edge is the edge")
    }

    @Test fun `a point picked lands where the marker is drawn`() {
        for (hue in listOf(0f, 45f, 133f, 250f, 359f)) for (sat in listOf(0.2f, 0.7f, 1f)) {
            val p = ColorWheel.position(hue, sat, 120f)
            val (h, s) = ColorWheel.pick(p.x, p.y, 120f)
            assertTrue(abs(h - hue) < 0.01f || abs(abs(h - hue) - 360f) < 0.01f, "hue $hue → $h")
            assertClose(sat, s)
        }
    }

    @Test fun `colours survive the trip to hue, strength and brightness and back`() {
        listOf(0xFF1F8A4C, 0xFFC2185B, 0xFF3A6EA5, 0xFFFFFFFF, 0xFF000000, 0xFF808080, 0xFFE07A1F).forEach { argb ->
            val c = Color(argb.toInt())
            val back = ColorWheel.hsv(c).color()
            assertTrue(abs(back.red - c.red) < 0.005f && abs(back.green - c.green) < 0.005f && abs(back.blue - c.blue) < 0.005f, "%08X".format(argb))
        }
        assertEquals(ColorWheel.Hsv(0f, 1f, 1f), ColorWheel.hsv(Color.Red))
        assertClose(120f, ColorWheel.hsv(Color.Green).hue)
    }

    private fun assertClose(expected: Float, actual: Float) = assertTrue(abs(expected - actual) < 0.001f, "expected $expected, got $actual")
}
