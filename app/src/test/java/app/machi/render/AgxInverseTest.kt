package app.machi.render

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.roundToInt

class AgxInverseTest {

    private fun srgb8(linear: FloatArray) = linear.map { (Colors.linearToSrgb(it) * 255f).roundToInt() }

    @Test fun forwardModelMatchesTheEmulator() {
        // M1: Skybox "#CFE3F2" came out as (184, 192, 197) on the emulator screen.
        assertEquals(listOf(184, 192, 197), srgb8(AgxInverse.toneMap(Colors.hexToLinear("#CFE3F2"))))
    }

    @Test fun inverseRoundTripsThePresetBackgrounds() {
        for (hex in listOf("#CFE3F2", "#141A2E", "#E7CFD2", "#F3D9B1", "#5B5079", "#7A8B5C")) {
            val target = Colors.hexToLinear(hex)
            val shown = AgxInverse.toneMap(AgxInverse.skyboxColorFor(target))
            val want = srgb8(target)
            val got = srgb8(shown)
            for (i in 0..2) assertEquals("$hex channel $i: $got vs $want", want[i].toDouble(), got[i].toDouble(), 1.0)
        }
    }

    @Test fun backgroundMeasuredOnTheEmulator() {
        // M3 day preset: city.json "#CFE3F2" = (207, 227, 242); the screen showed (206, 227, 243).
        val shown = srgb8(AgxInverse.toneMap(AgxInverse.skyboxColorFor(Colors.hexToLinear("#CFE3F2"))))
        assertEquals(listOf(207, 227, 242), shown)
    }
}
