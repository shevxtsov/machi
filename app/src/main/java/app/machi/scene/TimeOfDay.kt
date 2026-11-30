package app.machi.scene

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.floor

/**
 * Time-of-day phases from sunrise and sunset (pure, no Android).
 *
 * Windows: DAWN = sunrise ± 40 min, GOLDEN = the last hour before sunset, DUSK = 40 min after
 * sunset, DAY between DAWN and GOLDEN, NIGHT otherwise.
 *
 * Inside the windows the presets blend linearly through these keyframes:
 *
 *     sunrise−40 NIGHT → sunrise DAWN → sunrise+40 DAY … sunset−60 DAY → sunset−30 GOLDEN
 *     → sunset+20 DUSK → sunset+40 NIGHT
 *
 * so each transitional preset is shown pure at the middle of its window and the day never
 * jumps from one look to another.
 */
object TimeOfDay {
    const val MINUTE_MS = 60_000L
    const val DAY_MS = 24 * 60 * MINUTE_MS

    const val DAWN_HALF_MS = 40 * MINUTE_MS
    const val GOLDEN_MS = 60 * MINUTE_MS
    const val DUSK_MS = 40 * MINUTE_MS

    /** In dawn and dusk transitions a new static frame is drawn every 5 minutes. */
    const val TRANSITION_TICK_MS = 5 * MINUTE_MS

    /** Without weather data (first launch offline) the day is assumed to run 06:00–18:00 local time. */
    val FALLBACK_SUNRISE: LocalTime = LocalTime.of(6, 0)
    val FALLBACK_SUNSET: LocalTime = LocalTime.of(18, 0)

    private data class Key(val atMs: Long, val phase: DayPhase)

    /** Sun times for a day, or which phase to use when there are none (polar day or night). */
    data class SunTimes(val sunriseMs: Long?, val sunsetMs: Long?, val isDay: Boolean = true)

    fun blend(nowMs: Long, sun: SunTimes): PhaseBlend {
        val keys = keyframes(nowMs, sun) ?: return PhaseBlend.pure(polarPhase(nowMs, sun))
        if (nowMs < keys.first().atMs || nowMs >= keys.last().atMs) return PhaseBlend.pure(DayPhase.NIGHT)
        val phase = windowPhase(nowMs, keys)
        for (i in 0 until keys.size - 1) {
            val a = keys[i]
            val b = keys[i + 1]
            if (nowMs >= a.atMs && nowMs < b.atMs) {
                if (a.phase == b.phase) return PhaseBlend(phase, a.phase, a.phase, 0f)
                val t = (nowMs - a.atMs).toFloat() / (b.atMs - a.atMs).toFloat()
                return PhaseBlend(phase, a.phase, b.phase, t.coerceIn(0f, 1f))
            }
        }
        return PhaseBlend.pure(DayPhase.NIGHT)
    }

    /**
     * When the picture should be recomputed next: every [TRANSITION_TICK_MS] inside a blend
     * (never past its end), otherwise at the start of the next transition. Weather updates
     * trigger a recompute on their own.
     */
    fun nextUpdateAt(nowMs: Long, sun: SunTimes): Long {
        val today = keyframes(nowMs, sun) ?: return nextPolarCheck(nowMs)
        val tomorrow = keyframes(nowMs + DAY_MS, sun)?.takeIf { it.first().atMs > today.last().atMs }
        val keys = today + (tomorrow ?: emptyList())
        for (i in 0 until keys.size - 1) {
            val a = keys[i]
            val b = keys[i + 1]
            if (nowMs >= a.atMs && nowMs < b.atMs) {
                return if (a.phase != b.phase) minOf(nowMs + TRANSITION_TICK_MS, b.atMs) else b.atMs
            }
        }
        // Before the first keyframe (night): the next one starts dawn. After the last: tomorrow's.
        return keys.firstOrNull { it.atMs > nowMs }?.atMs ?: (nowMs + DAY_MS / 2)
    }

    /** Sun times when there is no weather yet: 06:00/18:00 in [zone] on the day of [nowMs]. */
    fun fallbackSunTimes(nowMs: Long, zone: ZoneId): SunTimes {
        val date = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return SunTimes(
            date.atTime(FALLBACK_SUNRISE).atZone(zone).toInstant().toEpochMilli(),
            date.atTime(FALLBACK_SUNSET).atZone(zone).toInstant().toEpochMilli(),
        )
    }

    /**
     * Keyframes for the day around [nowMs]. Weather gives sunrise and sunset of the day it was
     * fetched; they are moved by whole days so that [nowMs] is within 12 h of solar noon.
     * Returns null when there is no usable day (polar night/day, or a day too short for the windows).
     */
    private fun keyframes(nowMs: Long, sun: SunTimes): List<Key>? {
        val rise = sun.sunriseMs ?: return null
        val set = sun.sunsetMs ?: return null
        if (set - rise < DAWN_HALF_MS + GOLDEN_MS + 10 * MINUTE_MS || set - rise > DAY_MS - DAWN_HALF_MS - DUSK_MS) return null
        val noon = (rise + set) / 2
        val shift = floor((nowMs - noon + DAY_MS / 2).toDouble() / DAY_MS).toLong() * DAY_MS
        val r = rise + shift
        val s = set + shift
        return listOf(
            Key(r - DAWN_HALF_MS, DayPhase.NIGHT),
            Key(r, DayPhase.DAWN),
            Key(r + DAWN_HALF_MS, DayPhase.DAY),
            Key(s - GOLDEN_MS, DayPhase.DAY),
            Key(s - GOLDEN_MS / 2, DayPhase.GOLDEN),
            Key(s + DUSK_MS / 2, DayPhase.DUSK),
            Key(s + DUSK_MS, DayPhase.NIGHT),
        )
    }

    /** The window [nowMs] falls into (the phase name shown to the user). */
    private fun windowPhase(nowMs: Long, keys: List<Key>): DayPhase {
        val rise = keys[1].atMs
        val set = keys[5].atMs - DUSK_MS / 2
        return when {
            nowMs < rise - DAWN_HALF_MS -> DayPhase.NIGHT
            nowMs < rise + DAWN_HALF_MS -> DayPhase.DAWN
            nowMs < set - GOLDEN_MS -> DayPhase.DAY
            nowMs < set -> DayPhase.GOLDEN
            nowMs < set + DUSK_MS -> DayPhase.DUSK
            else -> DayPhase.NIGHT
        }
    }

    private fun polarPhase(nowMs: Long, sun: SunTimes): DayPhase {
        val rise = sun.sunriseMs
        val set = sun.sunsetMs
        // A very short day: no blending, just day between sunrise and sunset.
        if (rise != null && set != null && set > rise && set - rise < DAY_MS) {
            val noon = (rise + set) / 2
            val shift = floor((nowMs - noon + DAY_MS / 2).toDouble() / DAY_MS).toLong() * DAY_MS
            return if (nowMs >= rise + shift && nowMs < set + shift) DayPhase.DAY else DayPhase.NIGHT
        }
        return if (sun.isDay) DayPhase.DAY else DayPhase.NIGHT
    }

    private fun nextPolarCheck(nowMs: Long): Long = nowMs + 60 * MINUTE_MS
}
