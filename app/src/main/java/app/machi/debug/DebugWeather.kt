package app.machi.debug

import app.machi.data.weather.Coordinates
import app.machi.data.weather.WeatherCategory
import app.machi.data.weather.WeatherState
import app.machi.data.weather.WmoCode
import app.machi.scene.TimeOfDay
import app.machi.settings.DebugOverrides
import java.time.ZoneId

/**
 * Synthetic weather for the debug overrides (pure). Fields that are not overridden come from
 * the real weather. When the WMO code is overridden, precipitation and (unless set too) cloud
 * cover follow the code, so "clear" never keeps the real drizzle and "rain" never comes from
 * a blue sky.
 */
object DebugWeather {

    fun synthesize(
        real: WeatherState?,
        o: DebugOverrides,
        atMs: Long,
        cityCoordinates: Coordinates,
        zone: ZoneId,
    ): WeatherState {
        val base = real ?: neutral(atMs, cityCoordinates, zone)
        val wmo = o.wmo ?: base.wmo
        val temp = o.tempC ?: base.tempC
        var w = base.copy(
            tempC = temp,
            apparentC = if (o.tempC != null) temp else base.apparentC,
            wmo = wmo,
            fetchedAtEpochMs = atMs,
        )
        if (o.wmo != null) {
            val p = precipitationFor(WmoCode.describe(wmo).category)
            w = w.copy(
                precipMm = p.precipMm, rainMm = p.rainMm, showersMm = 0.0, snowfallCm = p.snowfallCm,
                cloudCover = typicalCloudCover(WmoCode.describe(wmo).category),
            )
        }
        o.cloudCover?.let { w = w.copy(cloudCover = it.coerceIn(0, 100)) }
        return w
    }

    data class Precipitation(val precipMm: Double, val rainMm: Double, val snowfallCm: Double)

    fun precipitationFor(c: WeatherCategory): Precipitation = when (c) {
        WeatherCategory.DRIZZLE -> Precipitation(0.3, 0.3, 0.0)
        WeatherCategory.RAIN -> Precipitation(2.0, 2.0, 0.0)
        WeatherCategory.STORM -> Precipitation(6.0, 6.0, 0.0)
        WeatherCategory.SNOW -> Precipitation(0.7, 0.0, 1.0)
        else -> Precipitation(0.0, 0.0, 0.0)
    }

    fun typicalCloudCover(c: WeatherCategory): Int = when (c) {
        WeatherCategory.CLEAR -> 5
        WeatherCategory.PARTLY_CLOUDY -> 45
        WeatherCategory.FOG -> 80
        WeatherCategory.STORM -> 100
        WeatherCategory.UNKNOWN -> 30
        else -> 95
    }

    /** Mild clear day at the city with 06:00/18:00 sun, when there is no real weather yet. */
    private fun neutral(atMs: Long, at: Coordinates, zone: ZoneId): WeatherState {
        val sun = TimeOfDay.fallbackSunTimes(atMs, zone)
        return WeatherState(
            tempC = 15.0, apparentC = 15.0, wmo = 0, isDay = true, cloudCover = 5,
            precipMm = 0.0, rainMm = 0.0, showersMm = 0.0, snowfallCm = 0.0, windKmh = 5.0,
            sunriseEpochMs = sun.sunriseMs, sunsetEpochMs = sun.sunsetMs, fetchedAtEpochMs = atMs,
            coordinates = at, timezone = zone.id,
        )
    }
}
