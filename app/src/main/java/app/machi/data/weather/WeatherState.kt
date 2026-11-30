package app.machi.data.weather

import kotlinx.serialization.Serializable
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
data class Coordinates(val lat: Double, val lon: Double) {

    /** Open-Meteo gets coordinates rounded to 2 decimals (~1 km): enough for weather, kinder to privacy. */
    fun rounded(decimals: Int = 2): Coordinates {
        val f = 10.0.pow(decimals)
        return Coordinates((lat * f).roundToLong() / f, (lon * f).roundToLong() / f)
    }

    /** Great-circle distance in kilometres. */
    fun distanceKm(other: Coordinates): Double {
        val r = 6371.0
        val dLat = Math.toRadians(other.lat - lat)
        val dLon = Math.toRadians(other.lon - lon)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

/** Current weather, as used by the cards and (from M4) by the scene mapper. */
@Serializable
data class WeatherState(
    val tempC: Double,
    val apparentC: Double,
    val wmo: Int,
    val isDay: Boolean,
    val cloudCover: Int,
    val precipMm: Double,
    val rainMm: Double,
    val showersMm: Double,
    val snowfallCm: Double,
    val windKmh: Double,
    /** Today's sunrise/sunset at the weather point, epoch millis (null in polar day/night). */
    val sunriseEpochMs: Long?,
    val sunsetEpochMs: Long?,
    val fetchedAtEpochMs: Long,
    /** Coordinates the request was made for (rounded), used to detect a > 10 km move. */
    val coordinates: Coordinates,
    val timezone: String,
) {
    fun ageMs(nowEpochMs: Long): Long = (nowEpochMs - fetchedAtEpochMs).coerceAtLeast(0)

    /** Data older than an hour: the card shows its age instead of the condition. */
    fun isStale(nowEpochMs: Long): Boolean = ageMs(nowEpochMs) > STALE_AFTER_MS

    companion object {
        const val STALE_AFTER_MS = 60 * 60 * 1000L
    }
}

/** Where the weather is requested for. */
enum class LocationSource { DEVICE, SCENE_CITY, SCENE_CITY_FALLBACK }

data class WeatherLocation(val coordinates: Coordinates, val source: LocationSource)

/** One entry of the request log shown in diagnostics (last 10 are kept). */
@Serializable
data class WeatherRequestRecord(
    val startedAtEpochMs: Long,
    val durationMs: Long,
    val coordinates: Coordinates,
    val ok: Boolean,
    val error: String? = null,
    val attempt: Int = 0,
)
