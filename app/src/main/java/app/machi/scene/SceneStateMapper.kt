package app.machi.scene

import app.machi.data.weather.Coordinates
import app.machi.data.weather.WeatherCategory
import app.machi.data.weather.WeatherState
import app.machi.data.weather.WmoCode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max

/** Debug overrides as far as the scene is concerned (pure data; empty in release builds). */
data class SceneOverrides(
    /** Fixed time-of-day phase. */
    val phase: DayPhase? = null,
    /** Fixed date (season, sakura); the time of day still follows the clock or [phase]. */
    val date: LocalDate? = null,
    /** Synthetic weather instead of the real one… */
    val weather: WeatherState? = null,
    /** …with its own history, so debug never touches the real one. */
    val memory: WeatherMemory? = null,
    /** Debug clock for the weather history only ("+1 h" on the debug screen). */
    val historyOffsetMs: Long = 0L,
)

/** Inputs of [SceneStateMapper.map]: weather, time, coordinates, city settings, dark mode. */
data class SceneInputs(
    val weather: WeatherState?,
    val memory: WeatherMemory,
    val nowMs: Long,
    val zone: ZoneId,
    /** The city's point: decides the hemisphere while there is no weather yet. */
    val cityCoordinates: Coordinates,
    val config: SceneConfig,
    val darkMode: Boolean,
    val overrides: SceneOverrides = SceneOverrides(),
)

/**
 * (weather, time, coordinates, settings, dark mode) → [SceneState]. Pure, no Android.
 *
 * Rules that need history (snow hysteresis, wet hold) come from [WeatherHistory]; the latest
 * observation is folded in here if the memory has not seen it yet, so the result never
 * depends on which of the two arrived first.
 */
object SceneStateMapper {

    /**
     * Precipitation and overcast codes imply clouds even if cloud_cover says otherwise
     * (it mostly matters for debug overrides: rain under a clear sky looks wrong).
     */
    fun cloudFloor(category: WeatherCategory): Float = when (category) {
        WeatherCategory.STORM -> 1f
        WeatherCategory.OVERCAST -> 0.9f
        WeatherCategory.DRIZZLE, WeatherCategory.RAIN, WeatherCategory.SNOW -> 0.75f
        WeatherCategory.FOG -> 0.7f
        else -> 0f
    }

    fun map(i: SceneInputs): SceneState {
        val o = i.overrides
        val th = i.config.thresholds
        val palette = i.config.foliage
        val weather = o.weather ?: i.weather
        val memory = effectiveMemory(i)
        val historyNow = i.nowMs + o.historyOffsetMs

        val blend = o.phase?.let(PhaseBlend::pure) ?: TimeOfDay.blend(i.nowMs, sunTimes(weather, i.nowMs, i.zone))
        val date = o.date ?: Instant.ofEpochMilli(i.nowMs).atZone(i.zone).toLocalDate()
        val latitude = weather?.coordinates?.lat ?: i.cityCoordinates.lat
        val botanical = SeasonPalette.botanicalDate(date, latitude)
        val frost = memory.frost
        val foliage = SeasonPalette.withFrost(SeasonPalette.foliage(botanical, palette), frost, palette)
        val sakura = SeasonPalette.isSakura(botanical)
        val sakuraTint = if (sakura) SeasonPalette.withFrost(palette.sakura, frost, palette) else foliage

        val category = weather?.let { WmoCode.describe(it.wmo).category } ?: WeatherCategory.UNKNOWN
        val cloudPct = weather?.cloudCover ?: 0
        val cloudiness = max(cloudPct / 100f, cloudFloor(category)).coerceIn(0f, 1f)
        val fog = when {
            category == WeatherCategory.FOG -> FogLevel.FOG
            category == WeatherCategory.OVERCAST || cloudPct > th.hazeCloudPct -> FogLevel.HAZE
            else -> FogLevel.NONE
        }
        val precipitation = when {
            weather == null -> Precip.NONE
            category == WeatherCategory.SNOW || weather.snowfallCm > 0.0 -> Precip.SNOW
            category == WeatherCategory.RAIN || category == WeatherCategory.DRIZZLE ||
                category == WeatherCategory.STORM || weather.precipMm > 0.0 ||
                weather.rainMm > 0.0 || weather.showersMm > 0.0 -> Precip.RAIN
            else -> Precip.NONE
        }

        return SceneState(
            blend = blend,
            season = SeasonPalette.season(botanical),
            foliageTint = foliage,
            sakura = sakura,
            sakuraTint = sakuraTint,
            frost = frost,
            snow = WeatherHistory.snow(memory, historyNow, th),
            wetness = WeatherHistory.wetness(memory, historyNow, th),
            icing = WeatherHistory.icing(memory, historyNow, th),
            fog = fog,
            cloudiness = cloudiness,
            precipitation = precipitation,
            storm = category == WeatherCategory.STORM,
            emissiveOn = blend.phase == DayPhase.NIGHT || blend.phase == DayPhase.DUSK,
            darkMode = i.darkMode,
        )
    }

    /**
     * When the state may change next without new inputs: the time-of-day timer (unless the
     * phase is fixed), the end of the wet hold or of the snow's warm spell, and local midnight
     * (season and sakura go by date).
     */
    fun nextUpdateAt(i: SceneInputs): Long {
        val o = i.overrides
        val weather = o.weather ?: i.weather
        val candidates = mutableListOf<Long>()
        if (o.phase == null) candidates += TimeOfDay.nextUpdateAt(i.nowMs, sunTimes(weather, i.nowMs, i.zone))
        WeatherHistory.nextChangeAt(effectiveMemory(i), i.nowMs + o.historyOffsetMs, i.config.thresholds)
            ?.let { candidates += it - o.historyOffsetMs }
        if (o.date == null) {
            val today = Instant.ofEpochMilli(i.nowMs).atZone(i.zone).toLocalDate()
            candidates += today.plusDays(1).atStartOfDay(i.zone).toInstant().toEpochMilli()
        }
        return candidates.filter { it > i.nowMs }.minOrNull() ?: (i.nowMs + TimeOfDay.DAY_MS)
    }

    private fun effectiveMemory(i: SceneInputs): WeatherMemory {
        val o = i.overrides
        val weather = o.weather ?: i.weather
        val base = if (o.weather != null) o.memory ?: WeatherMemory() else i.memory
        return weather?.let { WeatherHistory.observe(base, Observation.of(it), i.config.thresholds) } ?: base
    }
}

/** Sunrise and sunset from the weather, or 06:00–18:00 local time without it. */
fun sunTimes(weather: WeatherState?, nowMs: Long, zone: ZoneId): TimeOfDay.SunTimes =
    weather?.let { TimeOfDay.SunTimes(it.sunriseEpochMs, it.sunsetEpochMs, it.isDay) }
        ?: TimeOfDay.fallbackSunTimes(nowMs, zone)
