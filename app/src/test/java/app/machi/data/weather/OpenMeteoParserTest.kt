package app.machi.data.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class OpenMeteoParserTest {

    private fun fixture() = javaClass.classLoader!!.getResource("open_meteo_osaka.json")!!.readText()

    @Test fun parsesSavedOsakaResponse() {
        val coords = Coordinates(34.65, 135.51)
        val w = OpenMeteoParser.parse(fixture(), coords, fetchedAtEpochMs = 1_000L)
        assertEquals("Asia/Tokyo", w.timezone)
        assertEquals(coords, w.coordinates)
        assertEquals(1_000L, w.fetchedAtEpochMs)
        assertTrue(w.tempC in -40.0..50.0)
        assertTrue(w.cloudCover in 0..100)
        val sunrise = assertNotNull(w.sunriseEpochMs).let { w.sunriseEpochMs!! }
        val sunset = w.sunsetEpochMs!!
        assertTrue(sunset > sunrise)
        // Sunrise in Osaka is in the morning local time (UTC+9).
        val localHour = Instant.ofEpochMilli(sunrise).atOffset(ZoneOffset.ofHours(9)).hour
        assertTrue("sunrise hour $localHour", localHour in 4..8)
    }

    @Test fun localTimesUseTheResponseOffset() {
        val body = """
            {"utc_offset_seconds":-18000,"timezone":"America/New_York",
             "current":{"temperature_2m":-6.6,"apparent_temperature":-11.0,"is_day":1,
                        "precipitation":0.4,"rain":0.0,"showers":0.0,"snowfall":0.28,
                        "weather_code":73,"cloud_cover":100,"wind_speed_10m":14.2},
             "daily":{"time":["2026-01-10"],"sunrise":["2026-01-10T07:20"],"sunset":["2026-01-10T16:49"]}}
        """.trimIndent()
        val w = OpenMeteoParser.parse(body, Coordinates(40.71, -74.01), 5L)
        assertEquals(-6.6, w.tempC, 1e-9)
        assertEquals(73, w.wmo)
        assertTrue(w.isDay)
        assertEquals(0.28, w.snowfallCm, 1e-9)
        assertEquals(Instant.parse("2026-01-10T12:20:00Z").toEpochMilli(), w.sunriseEpochMs)
    }

    @Test fun missingOptionalFieldsDefault() {
        val body = """{"current":{"temperature_2m":3.0,"weather_code":3}}"""
        val w = OpenMeteoParser.parse(body, Coordinates(0.0, 0.0), 0L)
        assertEquals(3.0, w.apparentC, 1e-9)
        assertEquals(null, w.sunriseEpochMs)
        assertFalse(w.isStale(0L))
    }

    @Test fun urlHasRoundedCoordinatesAndAllFields() {
        val url = OpenMeteoApi().url(Coordinates(34.652, 135.506).rounded()).toString()
        assertTrue(url, url.startsWith("https://api.open-meteo.com/v1/forecast?latitude=34.65&longitude=135.51"))
        assertTrue(url.contains("current=temperature_2m,apparent_temperature,is_day,precipitation,rain,showers,snowfall,weather_code,cloud_cover,wind_speed_10m"))
        assertTrue(url.contains("daily=sunrise,sunset"))
        assertTrue(url.contains("timezone=auto"))
        assertTrue(url.contains("forecast_days=1"))
    }

    @Test fun coordinatesRoundingAndDistance() {
        assertEquals(Coordinates(34.65, 135.51), Coordinates(34.6523, 135.5061).rounded())
        // Osaka → Kyoto ≈ 43 km.
        val d = Coordinates(34.69, 135.50).distanceKm(Coordinates(35.01, 135.77))
        assertTrue("$d", d in 40.0..46.0)
    }
}
