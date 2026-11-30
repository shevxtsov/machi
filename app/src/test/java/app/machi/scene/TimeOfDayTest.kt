package app.machi.scene

import app.machi.scene.TimeOfDay.MINUTE_MS
import app.machi.scene.TimeOfDay.SunTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TimeOfDayTest {

    private val zone = ZoneId.of("Asia/Tokyo")

    /** 1 December 2026 in Osaka: sunrise 06:42, sunset 16:47. */
    private fun at(h: Int, m: Int, day: Int = 1): Long =
        ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone).toInstant().toEpochMilli()

    private val sun = SunTimes(at(6, 42), at(16, 47))

    private fun blend(h: Int, m: Int, day: Int = 1) = TimeOfDay.blend(at(h, m, day), sun)

    @Test fun phaseWindows() {
        assertEquals(DayPhase.NIGHT, blend(3, 0).phase)
        assertEquals(DayPhase.NIGHT, blend(6, 1).phase)
        assertEquals(DayPhase.DAWN, blend(6, 2).phase) // sunrise − 40 min
        assertEquals(DayPhase.DAWN, blend(7, 21).phase)
        assertEquals(DayPhase.DAY, blend(7, 22).phase) // sunrise + 40 min
        assertEquals(DayPhase.DAY, blend(15, 46).phase)
        assertEquals(DayPhase.GOLDEN, blend(15, 47).phase) // last hour before sunset
        assertEquals(DayPhase.GOLDEN, blend(16, 46).phase)
        assertEquals(DayPhase.DUSK, blend(16, 47).phase) // sunset
        assertEquals(DayPhase.DUSK, blend(17, 26).phase)
        assertEquals(DayPhase.NIGHT, blend(17, 27).phase) // sunset + 40 min
        assertEquals(DayPhase.NIGHT, blend(23, 59).phase)
    }

    @Test fun pureMomentsOfEachPreset() {
        assertEquals(PhaseBlend.pure(DayPhase.NIGHT), blend(2, 0))
        assertEquals(PhaseBlend(DayPhase.DAY, DayPhase.DAY, DayPhase.DAY, 0f), blend(12, 0))
        // At sunrise DAWN is pure: the blend DAWN → DAY just starts.
        val sunrise = blend(6, 42)
        assertEquals(DayPhase.DAWN, sunrise.from)
        assertEquals(0f, sunrise.t, 1e-6f)
        // GOLDEN is pure 30 min before sunset, DUSK 20 min after.
        assertEquals(DayPhase.GOLDEN, blend(16, 17).from)
        assertEquals(0f, blend(16, 17).t, 1e-6f)
        assertEquals(DayPhase.DUSK, blend(17, 7).from)
        assertEquals(0f, blend(17, 7).t, 1e-6f)
    }

    @Test fun linearBlendInsideWindows() {
        val b = blend(6, 22) // half-way from sunrise−40 to sunrise
        assertEquals(DayPhase.DAWN, b.phase)
        assertEquals(DayPhase.NIGHT, b.from)
        assertEquals(DayPhase.DAWN, b.to)
        assertEquals(0.5f, b.t, 1e-4f)

        val g = blend(16, 2) // half-way from sunset−60 to sunset−30
        assertEquals(DayPhase.GOLDEN, g.phase)
        assertEquals(DayPhase.DAY, g.from)
        assertEquals(DayPhase.GOLDEN, g.to)
        assertEquals(0.5f, g.t, 1e-4f)

        val d = blend(16, 42) // 25 of 50 minutes from GOLDEN (sunset−30) to DUSK (sunset+20)
        assertEquals(DayPhase.GOLDEN, d.phase)
        assertEquals(DayPhase.GOLDEN, d.from)
        assertEquals(DayPhase.DUSK, d.to)
        assertEquals(0.5f, d.t, 1e-4f)

        val n = blend(17, 17) // half-way from DUSK to NIGHT
        assertEquals(DayPhase.DUSK, n.phase)
        assertEquals(DayPhase.NIGHT, n.to)
        assertEquals(0.5f, n.t, 1e-4f)
    }

    @Test fun dominantSwitchesMidTransition() {
        assertEquals(DayPhase.NIGHT, blend(6, 21).dominant)
        assertEquals(DayPhase.DAWN, blend(6, 23).dominant)
        assertFalse(blend(12, 0).inTransition)
        assertTrue(blend(6, 30).inTransition)
    }

    @Test fun staleSunTimesAreMovedToToday() {
        // Weather fetched yesterday (and two days ago): the windows still land on today.
        assertEquals(DayPhase.DAWN, TimeOfDay.blend(at(6, 42, day = 2), sun).phase)
        assertEquals(DayPhase.DUSK, TimeOfDay.blend(at(17, 0, day = 3), sun).phase)
        // Weather fetched today, asked shortly after midnight: night, not yesterday's dusk.
        assertEquals(PhaseBlend.pure(DayPhase.NIGHT), TimeOfDay.blend(at(0, 30, day = 2), sun))
    }

    @Test fun nextUpdateEveryFiveMinutesInTransitions() {
        assertEquals(at(6, 27), TimeOfDay.nextUpdateAt(at(6, 22), sun))
        // Never past the end of a blend segment: sunrise is a keyframe.
        assertEquals(at(6, 42), TimeOfDay.nextUpdateAt(at(6, 40), sun))
        assertEquals(at(16, 52), TimeOfDay.nextUpdateAt(at(16, 47), sun))
    }

    @Test fun nextUpdateOutsideTransitionsIsTheNextWindow() {
        assertEquals(at(15, 47), TimeOfDay.nextUpdateAt(at(12, 0), sun)) // golden hour starts
        assertEquals(at(6, 2), TimeOfDay.nextUpdateAt(at(3, 0), sun)) // dawn starts
        assertEquals(at(6, 2, day = 2), TimeOfDay.nextUpdateAt(at(21, 0), sun)) // tomorrow's dawn
    }

    @Test fun polarDayAndNight() {
        val now = at(12, 0)
        assertEquals(PhaseBlend.pure(DayPhase.DAY), TimeOfDay.blend(now, SunTimes(null, null, isDay = true)))
        assertEquals(PhaseBlend.pure(DayPhase.NIGHT), TimeOfDay.blend(now, SunTimes(null, null, isDay = false)))
        assertEquals(now + 60 * MINUTE_MS, TimeOfDay.nextUpdateAt(now, SunTimes(null, null, isDay = false)))
    }

    @Test fun veryShortDayHasNoBlending() {
        val short = SunTimes(at(11, 30), at(12, 30)) // too short for the dawn and golden windows
        assertEquals(PhaseBlend.pure(DayPhase.DAY), TimeOfDay.blend(at(12, 0), short))
        assertEquals(PhaseBlend.pure(DayPhase.NIGHT), TimeOfDay.blend(at(13, 0), short))
    }

    @Test fun fallbackWithoutWeatherIsSixToEighteen() {
        val s = TimeOfDay.fallbackSunTimes(at(12, 0), zone)
        assertEquals(at(6, 0), s.sunriseMs)
        assertEquals(at(18, 0), s.sunsetMs)
        assertEquals(DayPhase.GOLDEN, TimeOfDay.blend(at(17, 30), s).phase)
    }
}
