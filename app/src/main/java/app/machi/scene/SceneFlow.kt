package app.machi.scene

import app.machi.data.weather.Coordinates
import app.machi.data.weather.WeatherState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import java.time.ZoneId

/**
 * Static frames of one city: the scene state and its lighting, recomputed when the weather,
 * its history, the debug overrides or the host dark theme change, and on a timer — every
 * 5 minutes inside dawn and dusk blends, at the start of the next transition, when the wet
 * hold ends or the snow melts, and at local midnight. Equal results are dropped, so the
 * renderer draws a frame only when the picture really changes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun sceneFlow(
    presets: Map<DayPhase, ScenePreset>,
    config: SceneConfig,
    cityCoordinates: Coordinates,
    weather: Flow<WeatherState?>,
    memory: Flow<WeatherMemory>,
    overrides: Flow<SceneOverrides>,
    darkMode: Flow<Boolean>,
    now: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault(),
): Flow<SceneFrame> = combine(weather, memory, overrides, darkMode) { w, m, o, d -> Inputs(w, m, o, d) }
    .transformLatest { (w, m, o, dark) ->
        while (true) {
            val t = now()
            val inputs = SceneInputs(w, m, t, zone, cityCoordinates, config, dark, o)
            val state = SceneStateMapper.map(inputs)
            emit(SceneFrame(state, LightingMixer.forScene(presets, state, config.fog)))
            delay((SceneStateMapper.nextUpdateAt(inputs) - t).coerceAtLeast(MIN_TICK_MS))
        }
    }
    .distinctUntilChanged()

private data class Inputs(
    val weather: WeatherState?,
    val memory: WeatherMemory,
    val overrides: SceneOverrides,
    val darkMode: Boolean,
)

private const val MIN_TICK_MS = 1_000L
