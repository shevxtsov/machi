package app.machi.data.weather

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Weather source abstraction, so the repository can be tested without network. */
fun interface WeatherApi {
    suspend fun fetch(coordinates: Coordinates): WeatherState
}

/**
 * One GET to Open-Meteo straight from the phone. No key needed; free for non-commercial use
 * up to 10 000 requests a day — this app makes about 100. Attribution (CC BY 4.0) is on the
 * phone "About" screen.
 */
class OpenMeteoApi(
    private val client: OkHttpClient = defaultClient(),
    private val baseUrl: HttpUrl = BASE_URL.toHttpUrl(),
    private val now: () -> Long = System::currentTimeMillis,
) : WeatherApi {

    override suspend fun fetch(coordinates: Coordinates): WeatherState = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url(coordinates)).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            OpenMeteoParser.parse(response.body.string(), coordinates, now())
        }
    }

    fun url(coordinates: Coordinates): HttpUrl = baseUrl.newBuilder()
        .addQueryParameter("latitude", "%.2f".format(Locale.US, coordinates.lat))
        .addQueryParameter("longitude", "%.2f".format(Locale.US, coordinates.lon))
        .addEncodedQueryParameter("current", CURRENT_FIELDS)
        .addEncodedQueryParameter("daily", "sunrise,sunset")
        .addQueryParameter("timezone", "auto")
        .addQueryParameter("forecast_days", "1")
        .build()

    companion object {
        const val BASE_URL = "https://api.open-meteo.com/v1/forecast"
        const val CURRENT_FIELDS = "temperature_2m,apparent_temperature,is_day,precipitation,rain," +
            "showers,snowfall,weather_code,cloud_cover,wind_speed_10m"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}

/** Pure JSON → WeatherState conversion (unit-tested against a saved response). */
object OpenMeteoParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(body: String, requestedFor: Coordinates, fetchedAtEpochMs: Long): WeatherState {
        val r = json.decodeFromString(Response.serializer(), body)
        val c = r.current
        val offset = ZoneOffset.ofTotalSeconds(r.utcOffsetSeconds)
        fun localToEpoch(s: String?): Long? = s?.let {
            runCatching { LocalDateTime.parse(it).toEpochSecond(offset) * 1000 }.getOrNull()
        }
        return WeatherState(
            tempC = c.temperature ?: throw IOException("no temperature_2m"),
            apparentC = c.apparent ?: c.temperature,
            wmo = c.weatherCode ?: throw IOException("no weather_code"),
            isDay = (c.isDay ?: 1) == 1,
            cloudCover = c.cloudCover ?: 0,
            precipMm = c.precipitation ?: 0.0,
            rainMm = c.rain ?: 0.0,
            showersMm = c.showers ?: 0.0,
            snowfallCm = c.snowfall ?: 0.0,
            windKmh = c.windSpeed ?: 0.0,
            sunriseEpochMs = localToEpoch(r.daily?.sunrise?.firstOrNull()),
            sunsetEpochMs = localToEpoch(r.daily?.sunset?.firstOrNull()),
            fetchedAtEpochMs = fetchedAtEpochMs,
            coordinates = requestedFor,
            timezone = r.timezone,
        )
    }

    @Serializable
    private data class Response(
        @SerialName("utc_offset_seconds") val utcOffsetSeconds: Int = 0,
        val timezone: String = "GMT",
        val current: Current,
        val daily: Daily? = null,
    )

    @Serializable
    private data class Current(
        @SerialName("temperature_2m") val temperature: Double? = null,
        @SerialName("apparent_temperature") val apparent: Double? = null,
        @SerialName("is_day") val isDay: Int? = null,
        val precipitation: Double? = null,
        val rain: Double? = null,
        val showers: Double? = null,
        val snowfall: Double? = null,
        @SerialName("weather_code") val weatherCode: Int? = null,
        @SerialName("cloud_cover") val cloudCover: Int? = null,
        @SerialName("wind_speed_10m") val windSpeed: Double? = null,
    )

    @Serializable
    private data class Daily(
        val sunrise: List<String?> = emptyList(),
        val sunset: List<String?> = emptyList(),
    )
}
