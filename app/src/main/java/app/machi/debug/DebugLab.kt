package app.machi.debug

import app.machi.city.City
import app.machi.data.weather.WeatherState
import app.machi.scene.Observation
import app.machi.scene.SceneOverrides
import app.machi.scene.WeatherHistory
import app.machi.scene.WeatherMemory
import app.machi.settings.DebugOverrides
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * The debug side of the scene (application-level, so the phone preview and Android Auto
 * see the same thing; in release builds the overrides are always empty and it stays idle).
 *
 * - Turns the stored overrides into [SceneOverrides]: synthetic weather from the overridden
 *   fields, fed into a **separate** weather history, so debug never touches the real one.
 * - A debug clock for that history ("+1 ч"), to check by hand that the snow stays near zero
 *   and leaves after 3 warm hours.
 * - "Прогнать все состояния": [DebugScenarios] step by step, 3 s each, then back to the
 *   stored overrides.
 */
class DebugLab(
    private val scope: CoroutineScope,
    manual: StateFlow<DebugOverrides>,
    private val realWeather: StateFlow<WeatherState?>,
    private val city: StateFlow<City>,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    data class Run(val index: Int, val total: Int, val step: DebugScenarios.Step)

    data class State(
        /** Overrides in effect: the running scenario step, or the stored ones. */
        val overrides: DebugOverrides = DebugOverrides(),
        val run: Run? = null,
        /** Synthetic weather; null when no weather field is overridden. */
        val weather: WeatherState? = null,
        /** History of the synthetic weather. */
        val memory: WeatherMemory = WeatherMemory(),
        val clockOffsetMs: Long = 0L,
    ) {
        val sceneOverrides: SceneOverrides
            get() = SceneOverrides(
                phase = overrides.phase,
                date = overrides.date,
                weather = weather,
                memory = if (weather != null) memory else null,
                historyOffsetMs = if (weather != null) clockOffsetMs else 0L,
            )
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val sceneOverrides: Flow<SceneOverrides> = state.map { it.sceneOverrides }.distinctUntilChanged()

    private var stored = DebugOverrides()
    private var scenario: DebugOverrides? = null
    private var run: Run? = null
    private var memory = WeatherMemory()
    private var offsetMs = 0L
    private var weather: WeatherState? = null
    /** Synthetic weather last fed into the history, without its time. */
    private var lastObserved: WeatherState? = null
    private var runJob: Job? = null

    val running: Boolean get() = runJob?.isActive == true

    init {
        scope.launch {
            combine(manual, realWeather) { m, _ -> m }.collect {
                stored = it
                refresh(force = false)
            }
        }
    }

    /** Debug clock forward: the overridden weather is observed again [ms] later. */
    fun advanceClock(ms: Long) {
        offsetMs += ms
        refresh(force = true)
    }

    /** Forget the debug history and the debug clock. */
    fun resetHistory() {
        clearHistory()
        refresh(force = true)
    }

    fun runAll() {
        if (running) return
        runJob = scope.launch {
            try {
                val steps = DebugScenarios.steps
                for ((i, step) in steps.withIndex()) {
                    apply(Run(i + 1, steps.size, step))
                    delay(DebugScenarios.STEP_MS)
                }
            } finally {
                scenario = null
                run = null
                clearHistory()
                refresh(force = true)
            }
        }
    }

    fun stopRun() {
        runJob?.cancel()
    }

    /** One scenario step: fresh history, its prehistory replayed on the debug clock, then its weather. */
    private fun apply(r: Run) {
        clearHistory()
        run = r
        for (point in r.step.history) {
            scenario = point.overrides
            refresh(force = true, publish = false)
            offsetMs += point.thenMs
        }
        scenario = r.step.overrides
        refresh(force = true)
    }

    private fun clearHistory() {
        memory = WeatherMemory()
        offsetMs = 0L
        lastObserved = null
        weather = null
    }

    private fun refresh(force: Boolean, publish: Boolean = true) {
        val o = scenario ?: stored
        if (!o.overridesWeather) {
            // Real weather again: the next debug session starts from a clean history.
            clearHistory()
        } else {
            val c = city.value
            val at = maxOf(now() + offsetMs, (memory.lastAtMs ?: Long.MIN_VALUE) + 1)
            val synth = DebugWeather.synthesize(realWeather.value, o, at, c.coordinates, zone)
            val content = synth.copy(fetchedAtEpochMs = 0L)
            if (force || content != lastObserved) {
                memory = WeatherHistory.observe(memory, Observation.of(synth), c.sceneConfig.thresholds)
                lastObserved = content
                weather = synth
            }
        }
        if (publish) _state.value = State(o, run, weather, memory, offsetMs)
    }
}
