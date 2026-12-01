package app.machi.scene

import app.machi.data.weather.Coordinates
import app.machi.data.weather.WeatherState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class SceneFlowTest {

    private val zone = ZoneId.of("Asia/Tokyo")
    private fun at(h: Int, m: Int, month: Int = 12, day: Int = 1): Long =
        ZonedDateTime.of(2026, month, day, h, m, 0, 0, zone).toInstant().toEpochMilli()

    private fun preset(ev: Double) = ScenePreset(
        135.0, 40.0, Rgb(1f, 1f, 1f), 1000.0, "day_clear", 100.0, Rgb(1f, 1f, 1f), ev,
        emissive = false, bloom = false, shadows = true, grading = GradingSpec(), darkModeEv = 1.0,
    )

    private val presets = mapOf(
        DayPhase.NIGHT to preset(10.0), DayPhase.DAWN to preset(13.0), DayPhase.DAY to preset(15.0),
        DayPhase.GOLDEN to preset(14.0), DayPhase.DUSK to preset(12.0),
    )

    private fun weather(cloud: Int = 10, wmo: Int = 1, fetchedAt: Long = at(6, 0), month: Int = 12, day: Int = 1) = WeatherState(
        tempC = 5.0, apparentC = 3.0, wmo = wmo, isDay = true, cloudCover = cloud, precipMm = 0.0, rainMm = 0.0,
        showersMm = 0.0, snowfallCm = 0.0, windKmh = 5.0,
        sunriseEpochMs = at(6, 42, month, day), sunsetEpochMs = at(16, 47, month, day),
        fetchedAtEpochMs = fetchedAt, coordinates = Coordinates(34.65, 135.51), timezone = "Asia/Tokyo",
    )

    private class Harness(val scope: TestScope, start: Long) {
        val weather = MutableStateFlow<WeatherState?>(null)
        val memory = MutableStateFlow(WeatherMemory())
        val overrides = MutableStateFlow(SceneOverrides())
        val dark = MutableStateFlow(false)
        val seen = mutableListOf<SceneFrame>()
        private val origin = scope.testScheduler.currentTime
        val clock: () -> Long = { start + scope.testScheduler.currentTime - origin }

        /** What WeatherHistoryRepository does: every new observation goes into the memory. */
        fun observe(w: WeatherState) {
            memory.value = WeatherHistory.observe(memory.value, Observation.of(w), SceneThresholds())
            weather.value = w
        }
    }

    private fun TestScope.collect(h: Harness) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sceneFlow(
                presets, SceneConfig(), Coordinates(34.65, 135.51),
                h.weather, h.memory, h.overrides, h.dark, h.clock, zone,
            ).toList(h.seen)
        }
    }

    @Test fun framesEveryFiveMinutesAtDawnOnly() = runTest {
        val h = Harness(this, at(6, 2)).also { it.weather.value = weather() }
        collect(h)
        assertEquals(1, h.seen.size)
        advanceTimeBy(40 * 60_000L + 1) // 06:02 → 06:42: eight 5-minute steps
        assertEquals(9, h.seen.size)
        assertEquals(DayPhase.DAWN, h.seen.last().lighting.blend.from)
        advanceTimeBy(40 * 60_000L) // up to 07:22, the end of dawn
        assertEquals(17, h.seen.size)
        assertEquals(15.0, h.seen.last().lighting.ev100, 1e-9)
        advanceTimeBy(8 * 60 * 60_000L) // the whole day: nothing changes until golden hour
        assertEquals(17, h.seen.size)
        advanceTimeBy(27 * 60_000L) // 15:22 → 15:49: golden hour started at 15:47
        assertEquals(18, h.seen.size)
        assertEquals(DayPhase.GOLDEN, h.seen.last().state.phase)
    }

    @Test fun weatherUpdateRecomputesButEqualResultIsDropped() = runTest {
        val h = Harness(this, at(12, 0)).also { it.weather.value = weather() }
        collect(h)
        h.weather.value = weather().copy(tempC = 6.0) // same sun, same clouds: same picture
        assertEquals(1, h.seen.size)
        h.weather.value = weather(cloud = 95) // overcast: shadows off, haze
        assertEquals(2, h.seen.size)
        assertEquals(false, h.seen.last().lighting.shadows)
        assertEquals(FogLevel.HAZE, h.seen.last().state.fog)
    }

    @Test fun overrideFixesThePhaseAndStopsTheTimer() = runTest {
        val h = Harness(this, at(6, 2)).also { it.weather.value = weather() }
        collect(h)
        h.overrides.value = SceneOverrides(phase = DayPhase.NIGHT)
        assertEquals(PhaseBlend.pure(DayPhase.NIGHT), h.seen.last().state.blend)
        assertTrue(h.seen.last().state.emissiveOn)
        val count = h.seen.size
        advanceTimeBy(60 * 60_000L)
        assertEquals(count, h.seen.size)
        for (phase in DayPhase.entries) {
            h.overrides.value = SceneOverrides(phase = phase)
            assertEquals(phase, h.seen.last().state.phase)
        }
        h.overrides.value = SceneOverrides()
        assertTrue(h.seen.last().state.blend.inTransition)
    }

    @Test fun darkModeChangeEmits() = runTest {
        val h = Harness(this, at(12, 0)).also { it.weather.value = weather() }
        collect(h)
        h.dark.value = true
        assertEquals(2, h.seen.size)
        assertEquals(16.0, h.seen.last().lighting.ev100, 1e-9)
        assertTrue(h.seen.last().state.darkMode)
    }

    @Test fun withoutWeatherUsesSixToEighteen() = runTest {
        val h = Harness(this, at(17, 30))
        collect(h)
        assertEquals(DayPhase.GOLDEN, h.seen.single().state.phase)
    }

    @Test fun wetSurfacesDryThirtyMinutesAfterTheRainWithoutNewWeather() = runTest {
        val h = Harness(this, at(12, 0))
        h.observe(weather(wmo = 63, fetchedAt = at(12, 0)))
        collect(h)
        assertEquals(1f, h.seen.last().state.wetness)
        advanceTimeBy(15 * 60_000L)
        h.observe(weather(wmo = 2, fetchedAt = at(12, 15)))
        assertEquals(1f, h.seen.last().state.wetness) // still wet 15 min later
        val frames = h.seen.size
        advanceTimeBy(14 * 60_000L) // 12:29
        assertEquals(frames, h.seen.size)
        advanceTimeBy(61_000L) // 12:30:01 — the timer fires on its own, no weather update
        assertEquals(frames + 1, h.seen.size)
        assertEquals(0f, h.seen.last().state.wetness)
    }

    @Test fun snowMeltsOnTheTimerAfterThreeWarmHours() = runTest {
        val h = Harness(this, at(9, 0))
        h.observe(weather(wmo = 73, fetchedAt = at(9, 0)).copy(tempC = -2.0))
        collect(h)
        assertEquals(SnowLevel.HEAVY, h.seen.last().state.snow)
        advanceTimeBy(15 * 60_000L)
        h.observe(weather(wmo = 1, fetchedAt = at(9, 15)).copy(tempC = 6.0))
        assertEquals(SnowLevel.HEAVY, h.seen.last().state.snow)
        advanceTimeBy(2 * 60 * 60_000L + 44 * 60_000L) // 11:59
        assertEquals(SnowLevel.HEAVY, h.seen.last().state.snow)
        advanceTimeBy(2 * 60_000L) // 12:01: three hours after the last cold reading
        assertEquals(SnowLevel.NONE, h.seen.last().state.snow)
    }

    @Test fun midnightBringsTheNextAutumnTint() = runTest {
        val h = Harness(this, at(23, 58, month = 10, day = 15))
        h.weather.value = weather(fetchedAt = at(20, 0, 10, 15), month = 10, day = 15).copy(tempC = 15.0)
        collect(h)
        val before = h.seen.last().state.foliageTint
        advanceTimeBy(3 * 60_000L)
        assertNotEquals(before, h.seen.last().state.foliageTint)
    }
}
