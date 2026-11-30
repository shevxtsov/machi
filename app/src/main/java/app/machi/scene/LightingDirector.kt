package app.machi.scene

import app.machi.data.weather.WeatherState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import java.time.ZoneId

/**
 * Lighting for the static frames: recomputed when the weather, the debug phase override or
 * the host dark theme change, and on a timer — every 5 minutes inside dawn and dusk blends,
 * otherwise once at the start of the next transition. Equal results are dropped, so the
 * renderer draws a frame only when the picture really changes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun lightingFlow(
    presets: Map<DayPhase, ScenePreset>,
    weather: Flow<WeatherState?>,
    phaseOverride: Flow<DayPhase?>,
    darkMode: Flow<Boolean>,
    now: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault(),
): Flow<Lighting> = combine(weather, phaseOverride, darkMode) { w, o, d -> Triple(w, o, d) }
    .transformLatest { (w, override, dark) ->
        while (true) {
            val t = now()
            val sun = sunTimes(w, t, zone)
            val blend = override?.let(PhaseBlend::pure) ?: TimeOfDay.blend(t, sun)
            emit(LightingMixer.mix(presets, blend, w?.cloudCover, dark))
            if (override != null) awaitCancellation()
            delay((TimeOfDay.nextUpdateAt(t, sun) - t).coerceAtLeast(MIN_TICK_MS))
        }
    }
    .distinctUntilChanged()

fun sunTimes(weather: WeatherState?, nowMs: Long, zone: ZoneId): TimeOfDay.SunTimes =
    weather?.let { TimeOfDay.SunTimes(it.sunriseEpochMs, it.sunsetEpochMs, it.isDay) }
        ?: TimeOfDay.fallbackSunTimes(nowMs, zone)

private const val MIN_TICK_MS = 1_000L
