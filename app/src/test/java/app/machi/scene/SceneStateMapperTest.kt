package app.machi.scene

import app.machi.data.weather.Coordinates
import app.machi.data.weather.WeatherState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** One test (or more) per row of the spec's "Погода → сцена" table. */
class SceneStateMapperTest {

    private val zone = ZoneId.of("Asia/Tokyo")
    private val osaka = Coordinates(34.65, 135.51)
    private val sydney = Coordinates(-33.87, 151.21)
    private val palette = FoliagePalette.DEFAULT
    private val noon = ZonedDateTime.of(2026, 7, 15, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun weather(
        wmo: Int = 0,
        temp: Double = 20.0,
        cloud: Int = 0,
        precip: Double = 0.0,
        snowfall: Double = 0.0,
        at: Long = noon,
        where: Coordinates = osaka,
    ) = WeatherState(
        tempC = temp, apparentC = temp, wmo = wmo, isDay = true, cloudCover = cloud, precipMm = precip,
        rainMm = 0.0, showersMm = 0.0, snowfallCm = snowfall, windKmh = 3.0,
        sunriseEpochMs = noon - 6 * HOUR, sunsetEpochMs = noon + 6 * HOUR,
        fetchedAtEpochMs = at, coordinates = where, timezone = zone.id,
    )

    private fun map(
        w: WeatherState? = weather(),
        date: LocalDate? = LocalDate.of(2026, 7, 15),
        memory: WeatherMemory = WeatherMemory(),
        now: Long = noon,
        phase: DayPhase? = null,
        config: SceneConfig = SceneConfig(),
        dark: Boolean = false,
    ) = SceneStateMapper.map(
        SceneInputs(w, memory, now, zone, osaka, config, dark, SceneOverrides(phase = phase, date = date)),
    )

    /** Feeds observations one by one, like WeatherHistoryRepository does, and maps the last one. */
    private fun mapHistory(vararg ws: WeatherState, now: Long = ws.last().fetchedAtEpochMs): SceneState {
        var m = WeatherMemory()
        for (w in ws) m = WeatherHistory.observe(m, Observation.of(w), SceneThresholds())
        return map(ws.last(), memory = m, now = now)
    }

    // ---- Деревья: сезон (с учётом полушария) ----------------------------------------------

    @Test fun seasonsInTheNorth() {
        assertEquals(Season.WINTER, map(date = LocalDate.of(2026, 1, 15)).season)
        assertEquals(palette.winter, map(date = LocalDate.of(2026, 1, 15)).foliageTint)
        assertEquals(palette.spring, map(date = LocalDate.of(2026, 5, 2)).foliageTint)
        assertEquals(Season.SUMMER, map(date = LocalDate.of(2026, 7, 15)).season)
        assertEquals(palette.summer, map(date = LocalDate.of(2026, 7, 15)).foliageTint)
        assertEquals(Season.AUTUMN, map(date = LocalDate.of(2026, 10, 15)).season)
    }

    @Test fun autumnGoesFromYellowGreenToRedDayByDay() {
        assertRgb(palette.autumnEarly, map(date = LocalDate.of(2026, 9, 1)).foliageTint)
        assertRgb(palette.autumnLate, map(date = LocalDate.of(2026, 11, 30)).foliageTint)
        val days = (0L..90L).map { map(date = LocalDate.of(2026, 9, 1).plusDays(it)).foliageTint }
        // Smooth: every day moves a little towards red, never jumps.
        for (i in 1 until days.size) {
            assertTrue(days[i].g <= days[i - 1].g)
            assertTrue(days[i - 1].g - days[i].g < 0.01f)
        }
        val mid = map(date = LocalDate.of(2026, 10, 15)).foliageTint
        assertTrue(mid.g < palette.autumnEarly.g && mid.g > palette.autumnLate.g)
    }

    @Test fun southernHemisphereIsHalfAYearLater() {
        fun south(date: LocalDate) = map(w = weather(where = sydney), date = date)
        assertEquals(Season.WINTER, south(LocalDate.of(2026, 7, 15)).season)
        assertEquals(Season.SUMMER, south(LocalDate.of(2026, 1, 15)).season)
        assertEquals(Season.AUTUMN, south(LocalDate.of(2026, 4, 20)).season)
        assertEquals(Season.SPRING, south(LocalDate.of(2026, 10, 1)).season)
        assertRgb(palette.autumnEarly, south(LocalDate.of(2026, 3, 1)).foliageTint)
    }

    @Test fun hemisphereFallsBackToTheCityWithoutWeather() {
        assertEquals(Season.SUMMER, map(w = null, date = LocalDate.of(2026, 7, 15)).season)
    }

    // ---- Деревья: сакура -------------------------------------------------------------------

    @Test fun sakuraWindowIsTwentyFifthOfMarchToFifteenthOfApril() {
        assertFalse(map(date = LocalDate.of(2026, 3, 24)).sakura)
        assertTrue(map(date = LocalDate.of(2026, 3, 25)).sakura)
        assertTrue(map(date = LocalDate.of(2026, 4, 15)).sakura)
        assertFalse(map(date = LocalDate.of(2026, 4, 16)).sakura)
        val bloom = map(date = LocalDate.of(2026, 4, 1))
        assertEquals(palette.sakura, bloom.sakuraTint)
        // Outside the window sakura trees look like ordinary foliage.
        val after = map(date = LocalDate.of(2026, 4, 20))
        assertEquals(after.foliageTint, after.sakuraTint)
    }

    @Test fun sakuraInTheSouthBloomsInSpringThere() {
        fun south(date: LocalDate) = map(w = weather(where = sydney), date = date).sakura
        assertFalse(south(LocalDate.of(2026, 4, 1)))
        assertFalse(south(LocalDate.of(2026, 9, 24)))
        assertTrue(south(LocalDate.of(2026, 9, 25)))
        assertTrue(south(LocalDate.of(2026, 10, 15)))
        assertFalse(south(LocalDate.of(2026, 10, 16)))
    }

    // ---- Деревья: иней -------------------------------------------------------------------

    @Test fun frostMixesAQuarterOfPaleGreyBlue() {
        val cold = map(w = weather(temp = 0.0), date = LocalDate.of(2026, 1, 15))
        assertTrue(cold.frost)
        assertEquals(palette.winter.lerp(palette.frost, 0.25f), cold.foliageTint)
        val mild = map(w = weather(temp = 0.5), date = LocalDate.of(2026, 1, 15))
        assertFalse(mild.frost)
        assertEquals(palette.winter, mild.foliageTint)
        val sakura = map(w = weather(temp = -1.0), date = LocalDate.of(2026, 3, 30))
        assertEquals(palette.sakura.lerp(palette.frost, 0.25f), sakura.sakuraTint)
    }

    // ---- Снег на крышах / снег везде ------------------------------------------------------

    @Test fun snowOnRoofsAtZero() {
        assertEquals(SnowLevel.LIGHT, map(w = weather(temp = 0.0)).snow)
        assertEquals(SnowLevel.LIGHT, map(w = weather(temp = -4.9)).snow)
        assertEquals(SnowLevel.NONE, map(w = weather(temp = 0.1)).snow)
    }

    @Test fun snowEverywhereWhenItSnowsOrBelowMinusFive() {
        assertEquals(SnowLevel.HEAVY, map(w = weather(temp = -5.0)).snow)
        for (code in listOf(71, 73, 75, 77, 85, 86)) {
            val s = map(w = weather(wmo = code, temp = 1.0))
            assertEquals("wmo $code", SnowLevel.HEAVY, s.snow)
            assertEquals(Precip.SNOW, s.precipitation)
        }
        assertEquals(SnowLevel.HEAVY, map(w = weather(wmo = 3, temp = 0.5, snowfall = 0.2)).snow)
    }

    @Test fun cityThresholdsOverrideTheDefaults() {
        val config = SceneConfig(thresholds = SceneThresholds(snowOnC = 1.0, snowHeavyC = -2.0))
        assertEquals(SnowLevel.LIGHT, map(w = weather(temp = 0.5), config = config).snow)
        assertEquals(SnowLevel.HEAVY, map(w = weather(temp = -2.0), config = config).snow)
    }

    // ---- Снег уходит (гистерезис) ----------------------------------------------------------

    @Test fun snowStaysBetweenZeroAndTwoAndLeavesAfterThreeWarmHours() {
        val snow = weather(wmo = 73, temp = -1.0, at = noon)
        assertEquals(SnowLevel.HEAVY, mapHistory(snow, weather(temp = 1.9, at = noon + HOUR)).snow)
        assertEquals(SnowLevel.HEAVY, mapHistory(snow, weather(temp = 5.0, at = noon + 2 * HOUR + 59 * MIN)).snow)
        assertEquals(SnowLevel.NONE, mapHistory(snow, weather(temp = 5.0, at = noon + 3 * HOUR)).snow)
        // Without new weather, the clock alone melts it once three hours have passed.
        assertEquals(
            SnowLevel.NONE,
            mapHistory(snow, weather(temp = 5.0, at = noon + 15 * MIN), now = noon + 3 * HOUR).snow,
        )
    }

    // ---- Мокрые поверхности ----------------------------------------------------------------

    @Test fun rainDrizzleAndStormMakeSurfacesWet() {
        for (code in listOf(51, 53, 55, 61, 63, 65, 80, 81, 82, 95, 96, 99)) {
            val s = map(w = weather(wmo = code))
            assertEquals("wmo $code", 1f, s.wetness)
            assertEquals("wmo $code", Precip.RAIN, s.precipitation)
            assertFalse(s.icing)
        }
        assertEquals(1f, map(w = weather(wmo = 2, precip = 0.2)).wetness)
        assertEquals(0f, map(w = weather(wmo = 2)).wetness)
        assertEquals(Precip.NONE, map(w = weather(wmo = 2)).precipitation)
    }

    @Test fun wetHoldsThirtyMinutesAfterTheRain() {
        val rain = weather(wmo = 63, at = noon)
        val dry = weather(wmo = 1, at = noon + 15 * MIN)
        assertEquals(1f, mapHistory(rain, dry, now = noon + 29 * MIN).wetness)
        assertEquals(0f, mapHistory(rain, dry, now = noon + 30 * MIN).wetness)
        assertEquals(0f, mapHistory(rain, weather(wmo = 1, at = noon + 30 * MIN)).wetness)
    }

    // ---- Изморозь -------------------------------------------------------------------------

    @Test fun freezingDrizzleAndRainAddIcing() {
        for (code in listOf(56, 57, 66, 67)) {
            val s = map(w = weather(wmo = code, temp = 0.5))
            assertTrue("wmo $code", s.icing)
            assertEquals("wmo $code", 1f, s.wetness)
        }
    }

    // ---- Туман / дымка / облачность --------------------------------------------------------

    @Test fun fogAndHaze() {
        assertEquals(FogLevel.FOG, map(w = weather(wmo = 45)).fog)
        assertEquals(FogLevel.FOG, map(w = weather(wmo = 48)).fog)
        assertEquals(FogLevel.HAZE, map(w = weather(wmo = 3, cloud = 40)).fog)
        assertEquals(FogLevel.HAZE, map(w = weather(wmo = 2, cloud = 81)).fog)
        assertEquals(FogLevel.NONE, map(w = weather(wmo = 2, cloud = 80)).fog)
        assertEquals(FogLevel.NONE, map(w = null).fog)
    }

    @Test fun cloudinessFollowsCloudCover() {
        assertEquals(0f, map(w = weather(cloud = 0)).cloudiness)
        assertEquals(0.5f, map(w = weather(wmo = 2, cloud = 50)).cloudiness)
        assertEquals(1f, map(w = weather(wmo = 2, cloud = 100)).cloudiness)
        // Rain or overcast codes never come from a clear sky.
        assertEquals(0.75f, map(w = weather(wmo = 61, cloud = 10)).cloudiness)
        assertEquals(0.9f, map(w = weather(wmo = 3, cloud = 10)).cloudiness)
    }

    @Test fun cloudsChangeTheLighting() {
        val presets = DayPhase.entries.associateWith {
            ScenePreset(
                160.0, 48.0, Rgb(1f, 1f, 1f), 100000.0, "day_clear", 8000.0, Rgb(0.6f, 0.75f, 0.9f), 14.7,
                emissive = false, bloom = false, shadows = true, grading = GradingSpec(), darkModeEv = 1.0,
            )
        }
        val clear = LightingMixer.forScene(presets, map(w = weather(cloud = 0)), FogConfig())
        val overcast = LightingMixer.forScene(presets, map(w = weather(wmo = 3, cloud = 100)), FogConfig())
        assertEquals(100000.0, clear.sunLux, 1e-6)
        assertEquals(35000.0, overcast.sunLux, 0.1)
        assertEquals("day_clear", clear.ibl)
        assertEquals("day_overcast", overcast.ibl)
        assertTrue(clear.shadows)
        assertFalse(overcast.shadows)
        assertTrue(overcast.fogDensity > 0.0)
        assertTrue(overcast.background.b - overcast.background.r < clear.background.b - clear.background.r)
    }

    // ---- Ночь ------------------------------------------------------------------------------

    @Test fun lightsAtNightAndDuskOnly() {
        assertTrue(map(phase = DayPhase.NIGHT).emissiveOn)
        assertTrue(map(phase = DayPhase.DUSK).emissiveOn)
        assertFalse(map(phase = DayPhase.DAY).emissiveOn)
        assertFalse(map(phase = DayPhase.DAWN).emissiveOn)
        assertFalse(map(phase = DayPhase.GOLDEN).emissiveOn)
        // By the clock: midnight is night.
        assertTrue(map(now = noon + 12 * HOUR).emissiveOn)
    }

    // ---- Гроза -----------------------------------------------------------------------------

    @Test fun thunderstormIsRainWithADarkerSkyAndNoFlashes() {
        val storm = map(w = weather(wmo = 95, cloud = 100))
        val rain = map(w = weather(wmo = 63, cloud = 100))
        assertTrue(storm.storm)
        assertFalse(rain.storm)
        assertEquals(rain.wetness, storm.wetness)
        assertEquals(Precip.RAIN, storm.precipitation)
        assertEquals(1f, storm.cloudiness)
        // The state is a pure function of its inputs: nothing alternates between frames.
        assertEquals(storm, map(w = weather(wmo = 95, cloud = 100)))
    }

    // ---- Прочее ----------------------------------------------------------------------------

    @Test fun darkModePassesThrough() {
        assertTrue(map(dark = true).darkMode)
        assertNotEquals(map(dark = true), map(dark = false))
    }

    @Test fun debugWeatherUsesItsOwnHistory() {
        val real = WeatherMemory(lastAtMs = noon - HOUR, snow = SnowLevel.HEAVY, snowKeptAtMs = noon - HOUR)
        val overrides = SceneOverrides(weather = weather(temp = 20.0), memory = WeatherMemory())
        val s = SceneStateMapper.map(SceneInputs(weather(), real, noon, zone, osaka, SceneConfig(), false, overrides))
        assertEquals(SnowLevel.NONE, s.snow)
    }

    private fun assertRgb(expected: Rgb, actual: Rgb) {
        assertEquals(expected.r, actual.r, 1e-5f)
        assertEquals(expected.g, actual.g, 1e-5f)
        assertEquals(expected.b, actual.b, 1e-5f)
    }

    private companion object {
        const val MIN = 60_000L
        const val HOUR = 60 * MIN
    }
}
