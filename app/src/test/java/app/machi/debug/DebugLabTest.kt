package app.machi.debug

import app.machi.city.AssetSource
import app.machi.city.CityRegistry
import app.machi.data.weather.Coordinates
import app.machi.data.weather.WeatherState
import app.machi.scene.DayPhase
import app.machi.scene.FogLevel
import app.machi.scene.Precip
import app.machi.scene.SceneInputs
import app.machi.scene.SceneState
import app.machi.scene.SceneStateMapper
import app.machi.scene.Season
import app.machi.scene.SnowLevel
import app.machi.scene.WeatherMemory
import app.machi.settings.DebugOverrides
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/** The debug lab end to end: overrides → synthetic weather + own history → SceneStateMapper. */
@OptIn(ExperimentalCoroutinesApi::class)
class DebugLabTest {

    private class FileAssets(private val root: File) : AssetSource {
        override fun list(dir: String) = File(root, dir).list()?.toList() ?: emptyList()
        override fun readText(path: String) = File(root, path).takeIf { it.isFile }?.readText()
    }

    private val city = CityRegistry(FileAssets(File("src/main/assets")), language = "ru").resolve(null)
    private val zone = ZoneId.of("Asia/Tokyo")
    private val start = 1_780_000_000_000L // 2026-05-28, Tokyo afternoon

    private class Lab(val lab: DebugLab, val manual: MutableStateFlow<DebugOverrides>, val scope: TestScope)

    private fun TestScope.lab(real: WeatherState? = null): Lab {
        val manual = MutableStateFlow(DebugOverrides())
        val lab = DebugLab(backgroundScope, manual, MutableStateFlow(real), MutableStateFlow(city), { start + testScheduler.currentTime }, zone)
        runCurrent()
        return Lab(lab, manual, this)
    }

    private fun Lab.scene(): SceneState = SceneStateMapper.map(
        SceneInputs(
            weather = null, memory = WeatherMemory(), nowMs = start + scope.testScheduler.currentTime, zone = zone,
            cityCoordinates = city.coordinates, config = city.sceneConfig, darkMode = false,
            overrides = lab.state.value.sceneOverrides,
        ),
    )

    @Test fun runAllShowsEveryRowOfTheTable() = runTest {
        val l = lab()
        l.lab.runAll()
        val seen = linkedMapOf<String, SceneState>()
        for ((i, step) in DebugScenarios.steps.withIndex()) {
            runCurrent()
            val run = l.lab.state.value.run
            assertEquals(i + 1, run?.index)
            assertEquals(step.title, run?.step?.title)
            seen[step.title] = l.scene()
            advanceTimeBy(DebugScenarios.STEP_MS)
        }
        runCurrent()
        assertNull(l.lab.state.value.run)
        assertNull(l.lab.state.value.weather) // back to the stored (empty) overrides and real weather

        // Every step is a different picture.
        val same = seen.entries.groupBy({ it.value }, { it.key }).values.filter { it.size > 1 }
        assertTrue("same picture: $same", same.isEmpty())
        val s = seen
        assertEquals(Season.SUMMER, s.getValue("Лето · ясный день").season)
        assertEquals(Season.WINTER, s.getValue("Зима").season)
        assertEquals(Season.SPRING, s.getValue("Весна").season)
        assertEquals(Season.AUTUMN, s.getValue("Осень · сентябрь").season)
        assertTrue(s.getValue("Осень · ноябрь").foliageTint.g < s.getValue("Осень · сентябрь").foliageTint.g)
        assertTrue(s.getValue("Сакура").sakura)
        with(s.getValue("Иней, снег на крышах")) { assertTrue(frost); assertEquals(SnowLevel.LIGHT, snow) }
        with(s.getValue("Идёт снег")) { assertEquals(SnowLevel.HEAVY, snow); assertEquals(Precip.SNOW, precipitation) }
        assertEquals(SnowLevel.HEAVY, s.getValue("+1,5 °C через час: снег лежит").snow)
        assertEquals(SnowLevel.NONE, s.getValue("+4 °C три часа без снега: снега нет").snow)
        with(s.getValue("Дождь")) { assertEquals(1f, wetness); assertEquals(Precip.RAIN, precipitation) }
        with(s.getValue("20 мин после дождя: ещё мокро")) { assertEquals(1f, wetness); assertEquals(Precip.NONE, precipitation) }
        with(s.getValue("Ледяной дождь")) { assertTrue(icing); assertEquals(SnowLevel.NONE, snow) }
        assertEquals(FogLevel.FOG, s.getValue("Туман").fog)
        assertEquals(FogLevel.HAZE, s.getValue("Пасмурно · дымка").fog)
        assertEquals(0.5f, s.getValue("Облачность 50 %").cloudiness)
        with(s.getValue("Облачность 80 %")) { assertEquals(0.8f, cloudiness); assertEquals(FogLevel.NONE, fog) }
        with(s.getValue("Ночь")) { assertEquals(DayPhase.NIGHT, phase); assertTrue(emissiveOn) }
        with(s.getValue("Сумерки")) { assertEquals(DayPhase.DUSK, phase); assertTrue(emissiveOn) }
        with(s.getValue("Гроза")) { assertTrue(storm); assertEquals(1f, wetness) }
        // Rows without snow, wet or night in them do not drag those in.
        with(s.getValue("Лето · ясный день")) {
            assertEquals(SnowLevel.NONE, snow); assertEquals(0f, wetness); assertFalse(emissiveOn); assertEquals(FogLevel.NONE, fog)
        }
    }

    @Test fun byHandSnowStaysAroundZeroAndLeavesAfterThreeWarmHours() = runTest {
        val l = lab()
        fun temp(t: Double) {
            l.manual.value = l.manual.value.copy(tempC = t, wmo = 0)
            runCurrent()
        }
        temp(-0.5)
        assertEquals(SnowLevel.LIGHT, l.scene().snow)
        for (t in listOf(0.5, 1.5, -0.5, 1.9, 2.5)) {
            temp(t)
            assertEquals("at $t °C", SnowLevel.LIGHT, l.scene().snow)
        }
        l.lab.advanceClock(60 * 60_000L)
        l.lab.advanceClock(60 * 60_000L)
        assertEquals(SnowLevel.LIGHT, l.scene().snow)
        l.lab.advanceClock(60 * 60_000L)
        advanceTimeBy(1_000L) // the user's taps take a moment of real time too
        assertEquals(SnowLevel.NONE, l.scene().snow)

        // Back to real weather: the debug history is forgotten.
        l.manual.value = DebugOverrides()
        runCurrent()
        assertNull(l.lab.state.value.weather)
        assertEquals(0L, l.lab.state.value.clockOffsetMs)
    }

    @Test fun stoppingTheRunRestoresTheStoredOverrides() = runTest {
        val l = lab()
        l.manual.value = DebugOverrides(phase = DayPhase.GOLDEN)
        runCurrent()
        l.lab.runAll()
        runCurrent()
        assertEquals(DayPhase.DAY, l.lab.state.value.overrides.phase)
        l.lab.stopRun()
        runCurrent()
        assertEquals(DebugOverrides(phase = DayPhase.GOLDEN), l.lab.state.value.overrides)
        assertNull(l.lab.state.value.run)
    }

    @Test fun syntheticWeatherFollowsTheCode() {
        val real = WeatherState(
            tempC = 12.0, apparentC = 10.0, wmo = 61, isDay = true, cloudCover = 100, precipMm = 3.0, rainMm = 3.0,
            showersMm = 0.0, snowfallCm = 0.0, windKmh = 10.0, sunriseEpochMs = 1L, sunsetEpochMs = 2L,
            fetchedAtEpochMs = 0L, coordinates = Coordinates(34.65, 135.51), timezone = "Asia/Tokyo",
        )
        val clear = DebugWeather.synthesize(real, DebugOverrides(wmo = 0), 5L, city.coordinates, zone)
        assertEquals(0.0, clear.precipMm, 0.0) // the real rain does not leak into "clear"
        assertEquals(5, clear.cloudCover)
        assertEquals(12.0, clear.tempC, 0.0) // not overridden: real
        assertEquals(5L, clear.fetchedAtEpochMs)
        assertEquals(1L, clear.sunriseEpochMs)
        val snow = DebugWeather.synthesize(real, DebugOverrides(wmo = 73, tempC = -2.0, cloudCover = 40), 5L, city.coordinates, zone)
        assertTrue(snow.snowfallCm > 0.0)
        assertEquals(40, snow.cloudCover)
        assertEquals(-2.0, snow.apparentC, 0.0)
        val onlyTemp = DebugWeather.synthesize(real, DebugOverrides(tempC = 30.0), 5L, city.coordinates, zone)
        assertEquals(3.0, onlyTemp.precipMm, 0.0) // code not overridden: real precipitation stays
        val noReal = DebugWeather.synthesize(null, DebugOverrides(tempC = -1.0), 5L, city.coordinates, zone)
        assertEquals(city.coordinates, noReal.coordinates)
        assertEquals(0, noReal.wmo)
    }
}
