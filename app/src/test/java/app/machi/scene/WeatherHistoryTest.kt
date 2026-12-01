package app.machi.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Rules with memory: snow hysteresis around zero, the 30-minute wet hold, frost. */
class WeatherHistoryTest {

    private val th = SceneThresholds()
    private val t0 = 1_780_000_000_000L

    private fun obs(at: Long, temp: Double, snowing: Boolean = false, wet: Boolean = false, icing: Boolean = false) =
        Observation(at, temp, snowing, wet, icing)

    private fun run(vararg o: Observation): WeatherMemory =
        o.fold(WeatherMemory()) { m, x -> WeatherHistory.observe(m, x, th) }

    @Test fun snowNeverBlinksAroundZero() {
        // A day of readings every 15 minutes wandering between −1 and +1.99 °C, no snowfall.
        val rnd = Random(42)
        var m = WeatherMemory()
        val levels = mutableListOf<SnowLevel>()
        for (i in 0 until 96) {
            val at = t0 + i * QUARTER
            val temp = if (i == 0) -0.5 else rnd.nextDouble(-1.0, 1.99)
            m = WeatherHistory.observe(m, obs(at, temp), th)
            levels += WeatherHistory.snow(m, at, th)
            // Between readings the clock alone must not change anything either.
            levels += WeatherHistory.snow(m, at + QUARTER - 1, th)
        }
        assertTrue(levels.all { it == SnowLevel.LIGHT })
    }

    @Test fun alternatingAcrossZeroEveryQuarterHourKeepsTheSnow() {
        var m = WeatherMemory()
        var changes = 0
        var last = SnowLevel.NONE
        for (i in 0 until 48) {
            val at = t0 + i * QUARTER
            m = WeatherHistory.observe(m, obs(at, if (i % 2 == 0) -0.3 else 1.5), th)
            val now = WeatherHistory.snow(m, at, th)
            if (now != last) changes++
            last = now
        }
        assertEquals(1, changes) // appeared once, never left
    }

    @Test fun snowLeavesOnlyAfterThreeWarmHoursInARow() {
        var m = run(obs(t0, -1.0))
        assertEquals(SnowLevel.LIGHT, m.snow)
        for (i in 1..11) { // +2 °C every 15 min up to 2 h 45 min
            m = WeatherHistory.observe(m, obs(t0 + i * QUARTER, 2.0), th)
            assertEquals(SnowLevel.LIGHT, WeatherHistory.snow(m, t0 + i * QUARTER, th))
        }
        assertEquals(SnowLevel.LIGHT, WeatherHistory.snow(m, t0 + 3 * HOUR - 1, th))
        assertEquals(SnowLevel.NONE, WeatherHistory.snow(m, t0 + 3 * HOUR, th))
        assertEquals(t0 + 3 * HOUR, WeatherHistory.nextChangeAt(m, t0 + 2 * HOUR, th))
        m = WeatherHistory.observe(m, obs(t0 + 3 * HOUR, 2.0), th)
        assertEquals(SnowLevel.NONE, m.snow)
    }

    @Test fun justBelowTheOffThresholdKeepsTheSnow() {
        val m = run(obs(t0, -1.0), obs(t0 + HOUR, 1.99), obs(t0 + 5 * HOUR, 1.99))
        assertEquals(SnowLevel.LIGHT, WeatherHistory.snow(m, t0 + 10 * HOUR, th))
        assertNull(WeatherHistory.nextChangeAt(m, t0 + 10 * HOUR, th))
    }

    @Test fun snowfallRestartsTheWarmSpell() {
        val m = run(
            obs(t0, -2.0, snowing = true),
            obs(t0 + 2 * HOUR, 3.0),
            obs(t0 + 2 * HOUR + QUARTER, 3.0, snowing = true), // wet snow at +3 °C
            obs(t0 + 4 * HOUR, 4.0),
        )
        assertEquals(SnowLevel.HEAVY, WeatherHistory.snow(m, t0 + 5 * HOUR, th))
        assertEquals(SnowLevel.NONE, WeatherHistory.snow(m, t0 + 5 * HOUR + QUARTER, th))
    }

    @Test fun heavySnowStaysHeavyWhileItIsCold() {
        val m = run(obs(t0, -6.0), obs(t0 + HOUR, -2.0), obs(t0 + 2 * HOUR, 1.0))
        assertEquals(SnowLevel.HEAVY, WeatherHistory.snow(m, t0 + 2 * HOUR, th))
        assertEquals(SnowLevel.HEAVY, run(obs(t0, -1.0), obs(t0 + HOUR, 1.0, snowing = true)).snow)
    }

    @Test fun aLongGapClearsStaleSnowAtOnce() {
        // Snow two days ago, the app was closed since; today it is +10 °C.
        val m = run(obs(t0, -3.0, snowing = true), obs(t0 + 48 * HOUR, 10.0))
        assertEquals(SnowLevel.NONE, WeatherHistory.snow(m, t0 + 48 * HOUR, th))
    }

    @Test fun wetHoldsThirtyMinutesAfterTheLastRain() {
        val m = run(obs(t0, 15.0, wet = true), obs(t0 + QUARTER, 15.0))
        assertEquals(1f, WeatherHistory.wetness(m, t0 + 30 * MIN - 1, th))
        assertEquals(0f, WeatherHistory.wetness(m, t0 + 30 * MIN, th))
        assertEquals(t0 + 30 * MIN, WeatherHistory.nextChangeAt(m, t0 + QUARTER, th))
        val longer = SceneThresholds(wetHoldMin = 45)
        assertEquals(1f, WeatherHistory.wetness(m, t0 + 40 * MIN, longer))
    }

    @Test fun latestDataStillSayingRainKeepsItWet() {
        val m = run(obs(t0, 15.0, wet = true))
        assertEquals(1f, WeatherHistory.wetness(m, t0 + 5 * HOUR, th))
        assertNull(WeatherHistory.nextChangeAt(m, t0 + HOUR, th))
    }

    @Test fun icingHoldsLikeWet() {
        val m = run(obs(t0, 0.5, wet = true, icing = true), obs(t0 + QUARTER, 0.5))
        assertTrue(WeatherHistory.icing(m, t0 + 20 * MIN, th))
        assertFalse(WeatherHistory.icing(m, t0 + 30 * MIN, th))
    }

    @Test fun frostHasOneDegreeOfHysteresis() {
        assertTrue(run(obs(t0, 0.0)).frost)
        assertTrue(run(obs(t0, 0.0), obs(t0 + QUARTER, 0.9)).frost)
        assertFalse(run(obs(t0, 0.0), obs(t0 + QUARTER, 1.1)).frost)
        assertFalse(run(obs(t0, 0.5)).frost)
    }

    @Test fun repeatedOrOlderObservationsAreIgnored() {
        val m = run(obs(t0, -3.0))
        assertSame(m, WeatherHistory.observe(m, obs(t0, 20.0), th))
        assertSame(m, WeatherHistory.observe(m, obs(t0 - HOUR, 20.0, wet = true), th))
    }

    private companion object {
        const val MIN = 60_000L
        const val QUARTER = 15 * MIN
        const val HOUR = 60 * MIN
    }
}
