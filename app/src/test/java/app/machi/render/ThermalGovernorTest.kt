package app.machi.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalGovernorTest {

    private val g = ThermalGovernor()
    private val min = 60_000L

    private fun status(s: Int, headroom: Float? = null) = ThermalReading(status = s, headroom = headroom)

    @Test fun levelsFromStatusAndHeadroom() {
        fun raw(r: ThermalReading) = ThermalGovernor.rawLevel(r)
        assertEquals(ThermalLevel.NORMAL, raw(status(ThermalStatus.NONE)))
        assertEquals(ThermalLevel.NORMAL, raw(status(ThermalStatus.LIGHT, 0.69f)))
        assertEquals(ThermalLevel.WARM, raw(status(ThermalStatus.MODERATE)))
        assertEquals(ThermalLevel.WARM, raw(status(ThermalStatus.LIGHT, 0.7f)))
        assertEquals(ThermalLevel.HOT, raw(status(ThermalStatus.SEVERE)))
        assertEquals(ThermalLevel.HOT, raw(status(ThermalStatus.CRITICAL)))
        assertEquals(ThermalLevel.HOT, raw(status(ThermalStatus.NONE, 0.9f)))
        assertEquals("no data = normal", ThermalLevel.NORMAL, raw(ThermalReading()))
        assertEquals("NaN headroom ignored (API 29)", ThermalLevel.NORMAL, raw(status(ThermalStatus.NONE, Float.NaN)))
    }

    @Test fun battery() {
        fun raw(pct: Int, charging: Boolean, s: Int = ThermalStatus.NONE) =
            ThermalGovernor.rawLevel(ThermalReading(status = s, batteryPercent = pct, charging = charging))
        assertEquals(ThermalLevel.BATTERY, raw(19, charging = false))
        assertEquals(ThermalLevel.NORMAL, raw(20, charging = false))
        assertEquals(ThermalLevel.NORMAL, raw(5, charging = true))
        assertEquals("battery is static-only, so it beats WARM", ThermalLevel.BATTERY, raw(10, false, ThermalStatus.MODERATE))
        assertEquals("HOT also lowers the resolution, so it beats BATTERY", ThermalLevel.HOT, raw(10, false, ThermalStatus.SEVERE))
    }

    @Test fun upIsImmediate() {
        assertEquals(ThermalLevel.NORMAL, g.update(status(ThermalStatus.NONE), 0))
        assertEquals(ThermalLevel.WARM, g.update(status(ThermalStatus.MODERATE), 1_000))
        assertEquals(ThermalLevel.HOT, g.update(status(ThermalStatus.SEVERE), 2_000))
    }

    @Test fun downOnlyAfterTwoCalmMinutes() {
        g.update(status(ThermalStatus.SEVERE), 0)
        assertEquals(ThermalLevel.HOT, g.update(status(ThermalStatus.NONE), 10_000))
        assertEquals(10_000 + 2 * min, g.nextDeadline())
        assertEquals(ThermalLevel.HOT, g.evaluate(10_000 + 2 * min - 1))
        assertEquals(ThermalLevel.NORMAL, g.evaluate(10_000 + 2 * min))
        assertNull(g.nextDeadline())
    }

    @Test fun aSpikeRestartsTheCalmTimer() {
        g.update(status(ThermalStatus.MODERATE), 0)
        g.update(status(ThermalStatus.NONE), 0)
        g.update(status(ThermalStatus.MODERATE), 90_000) // back up before 2 min
        assertEquals(ThermalLevel.WARM, g.update(status(ThermalStatus.NONE), 100_000))
        assertEquals(ThermalLevel.WARM, g.evaluate(100_000 + 2 * min - 1))
        assertEquals(ThermalLevel.NORMAL, g.evaluate(100_000 + 2 * min))
    }

    @Test fun stepsDownOneCalmStretchAtATime() {
        g.update(status(ThermalStatus.SEVERE), 0)
        g.update(status(ThermalStatus.MODERATE), 1_000)
        g.update(status(ThermalStatus.NONE), 60_000)
        // The highest level seen during the calm stretch: WARM, not NORMAL.
        assertEquals(ThermalLevel.WARM, g.evaluate(1_000 + 2 * min))
        assertEquals(ThermalLevel.WARM, g.evaluate(1_000 + 4 * min - 1))
        assertEquals(ThermalLevel.NORMAL, g.evaluate(1_000 + 4 * min))
    }

    @Test fun chargerAlsoWaitsTwoMinutes() {
        g.update(ThermalReading(batteryPercent = 15, charging = false), 0)
        assertEquals(ThermalLevel.BATTERY, g.level)
        assertEquals(ThermalLevel.BATTERY, g.update(ThermalReading(batteryPercent = 15, charging = true), 1_000))
        assertEquals(ThermalLevel.NORMAL, g.evaluate(1_000 + 2 * min))
    }

    @Test fun logLine() {
        val s = ThermalSnapshot(
            ThermalReading(ThermalStatus.LIGHT, 0.4213f, 78, true, 31.5f),
            ThermalLevel.NORMAL, ThermalLevel.NORMAL, null,
        )
        val modes = mapOf(
            "phone" to LiveStatus(),
            "car" to LiveStatus(LiveDecision(FrameMode.ANIMATED, 30, ThermalLevel.NORMAL, null)),
        )
        val line = ThermalLog.line(0L, s, modes)
        assertTrue(line, line.endsWith("LIGHT  headroom 0.42  battery 31.5 °C 78 % charging  level NORMAL  car=ANIMATED/30 phone=ON_DEMAND"))
    }
}
