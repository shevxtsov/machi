package app.machi.scene

import app.machi.data.weather.WeatherCategory
import app.machi.data.weather.WeatherState
import app.machi.data.weather.WmoCode
import kotlinx.serialization.Serializable

/** The facts of one weather observation that the rules with history need. */
data class Observation(
    /** When the weather was fetched. */
    val atMs: Long,
    val tempC: Double,
    /** It snows: WMO category SNOW or snowfall > 0. */
    val snowing: Boolean,
    /** Rain, drizzle, thunderstorm or any precipitation. */
    val wet: Boolean,
    /** Freezing drizzle or rain (WMO 56, 57, 66, 67). */
    val icing: Boolean,
) {
    companion object {
        private val WET = setOf(WeatherCategory.RAIN, WeatherCategory.DRIZZLE, WeatherCategory.STORM)

        fun of(w: WeatherState): Observation {
            val info = WmoCode.describe(w.wmo)
            return Observation(
                atMs = w.fetchedAtEpochMs,
                tempC = w.tempC,
                snowing = info.category == WeatherCategory.SNOW || w.snowfallCm > 0.0,
                wet = info.category in WET || w.precipMm > 0.0 || w.rainMm > 0.0 || w.showersMm > 0.0,
                icing = info.icing,
            )
        }
    }
}

/**
 * What the scene remembers between weather observations (persisted, so it survives a restart).
 *
 * "Latest observation was wet" is `wetAtMs == lastAtMs`; "latest observation keeps the snow"
 * is `snowKeptAtMs == lastAtMs`.
 */
@Serializable
data class WeatherMemory(
    /** Fetch time of the last observation taken into account. */
    val lastAtMs: Long? = null,
    /** Snow lying in the scene after the last observation (time-based melting not applied yet). */
    val snow: SnowLevel = SnowLevel.NONE,
    /** Last observation that kept the snow: colder than snowOffC, or snowing. */
    val snowKeptAtMs: Long? = null,
    /** Last observation with rain, drizzle, a thunderstorm or precipitation. */
    val wetAtMs: Long? = null,
    /** Last observation with freezing drizzle or rain. */
    val icingAtMs: Long? = null,
    /** Frost on the trees, with a 1 °C hysteresis. */
    val frost: Boolean = false,
)

/**
 * Rules of the weather → scene table that need history (pure, clock passed in):
 *
 * - snow appears at once: T ≤ snowOnC → LIGHT; snowfall or T ≤ snowHeavyC → HEAVY;
 * - snow leaves only after T ≥ snowOffC **and** no snowfall for 3 h in a row — measured from
 *   the last observation that was cold or snowy. Between 0 and +2 °C nothing changes, so the
 *   snow never blinks around zero, and after a long gap (app closed for days) a warm reading
 *   clears stale snow at once;
 * - wet surfaces hold for 30 min after the last wet observation (and as long as the latest
 *   data still says it rains);
 * - frost on the trees: on at T ≤ snowOnC, off above snowOnC + 1 °C.
 *
 * Observations older than or equal to the last one are ignored, so the same cached response
 * can be fed any number of times.
 */
object WeatherHistory {
    const val FROST_OFF_DELTA_C = 1.0

    fun observe(m: WeatherMemory, o: Observation, th: SceneThresholds): WeatherMemory {
        val last = m.lastAtMs
        if (last != null && o.atMs <= last) return m
        val keeps = o.snowing || o.tempC < th.snowOffC
        val keptAt = if (keeps) o.atMs else m.snowKeptAtMs
        var snow = m.snow
        if (!keeps && snow != SnowLevel.NONE && (keptAt == null || o.atMs - keptAt >= th.snowOffHoldMs)) {
            snow = SnowLevel.NONE
        }
        if (o.snowing || o.tempC <= th.snowHeavyC) {
            snow = SnowLevel.HEAVY
        } else if (o.tempC <= th.snowOnC && snow == SnowLevel.NONE) {
            snow = SnowLevel.LIGHT
        }
        val frost = when {
            o.tempC <= th.snowOnC -> true
            o.tempC > th.snowOnC + FROST_OFF_DELTA_C -> false
            else -> m.frost
        }
        return WeatherMemory(
            lastAtMs = o.atMs,
            snow = snow,
            snowKeptAtMs = keptAt,
            wetAtMs = if (o.wet) o.atMs else m.wetAtMs,
            icingAtMs = if (o.icing) o.atMs else m.icingAtMs,
            frost = frost,
        )
    }

    /** Snow at [nowMs]: the stored level, unless the warm spell has lasted long enough to melt it. */
    fun snow(m: WeatherMemory, nowMs: Long, th: SceneThresholds): SnowLevel {
        if (m.snow == SnowLevel.NONE) return SnowLevel.NONE
        val kept = m.snowKeptAtMs
        val latestKeeps = kept != null && kept == m.lastAtMs
        if (!latestKeeps && (kept == null || nowMs - kept >= th.snowOffHoldMs)) return SnowLevel.NONE
        return m.snow
    }

    fun wetness(m: WeatherMemory, nowMs: Long, th: SceneThresholds): Float =
        if (held(m.wetAtMs, m.lastAtMs, nowMs, th.wetHoldMs)) 1f else 0f

    fun icing(m: WeatherMemory, nowMs: Long, th: SceneThresholds): Boolean =
        held(m.icingAtMs, m.lastAtMs, nowMs, th.wetHoldMs)

    /**
     * The next moment the result may change without a new observation (end of the wet hold,
     * snow melting), or null. The scene flow schedules a recompute for it.
     */
    fun nextChangeAt(m: WeatherMemory, nowMs: Long, th: SceneThresholds): Long? {
        val candidates = mutableListOf<Long>()
        m.wetAtMs?.takeIf { it != m.lastAtMs }?.let { candidates += it + th.wetHoldMs }
        m.icingAtMs?.takeIf { it != m.lastAtMs }?.let { candidates += it + th.wetHoldMs }
        if (m.snow != SnowLevel.NONE) {
            m.snowKeptAtMs?.takeIf { it != m.lastAtMs }?.let { candidates += it + th.snowOffHoldMs }
        }
        return candidates.filter { it > nowMs }.minOrNull()
    }

    private fun held(at: Long?, last: Long?, nowMs: Long, holdMs: Long): Boolean =
        at != null && (at == last || nowMs - at < holdMs)
}
