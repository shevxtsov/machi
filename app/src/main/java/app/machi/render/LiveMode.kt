package app.machi.render

import android.os.SystemClock
import app.machi.data.car.MotionState
import app.machi.settings.DebugOverrides
import app.machi.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The live mode of one surface, for diagnostics and the heat log. */
data class LiveStatus(
    val decision: LiveDecision = LiveDecision(),
    /** Motion the policy used (the override when set). */
    val motion: MotionState = MotionState.UNKNOWN,
    val motionOverridden: Boolean = false,
    val settingOn: Boolean = true,
    val visible: Boolean = false,
    /** Animated time counted towards the 10-minute limit (at the last change). */
    val animatedMs: Long = 0L,
    /** When the 10-minute pause starts (SystemClock.elapsedRealtime), while animated. */
    val pauseAtMs: Long? = null,
)

/** Live modes of all surfaces ("car", "phone"), application-wide. */
class LiveRegistry {
    private val _modes = MutableStateFlow<Map<String, LiveStatus>>(emptyMap())
    val modes: StateFlow<Map<String, LiveStatus>> = _modes.asStateFlow()

    fun publish(name: String, status: LiveStatus) = _modes.update { it + (name to status) }

    fun remove(name: String) = _modes.update { it - name }
}

/**
 * Glue between the data and the [AnimationPolicy] for one renderer. Every input is a StateFlow
 * collected on the main thread without dispatch, so a speed sample that says MOVING reaches
 * [apply] (and the renderer drops back to static frames) inside the same listener callback.
 *
 * [setVisible] follows the screen's lifecycle (and holds the [ThermalMonitor] while visible);
 * [setWeather] gets the scene's weather key, whose change ends the 10-minute pause.
 */
class LiveMode(
    private val name: String,
    private val scope: CoroutineScope,
    private val motion: StateFlow<MotionState>,
    private val settings: StateFlow<Settings>,
    private val thermal: ThermalMonitor,
    private val overrides: StateFlow<DebugOverrides>,
    private val registry: LiveRegistry,
    private val apply: (LiveDecision) -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val policy = AnimationPolicy()
    private var visible = false
    private var weatherKey: Any? = null
    private var releaseThermal: (() -> Unit)? = null
    private var deadlineJob: Job? = null
    private var closed = false

    private val _status = MutableStateFlow(LiveStatus())
    val status: StateFlow<LiveStatus> = _status.asStateFlow()

    init {
        for (flow in listOf(motion, settings, thermal.state, overrides)) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect { evaluate() } }
        }
    }

    fun setVisible(visible: Boolean) {
        if (closed || visible == this.visible) return
        this.visible = visible
        if (visible) {
            if (releaseThermal == null) releaseThermal = thermal.acquire()
        } else {
            releaseThermal?.invoke()
            releaseThermal = null
        }
        evaluate()
    }

    fun setWeather(key: Any?) {
        if (closed || key == weatherKey) return
        weatherKey = key
        evaluate()
    }

    fun close() {
        if (closed) return
        closed = true
        deadlineJob?.cancel()
        releaseThermal?.invoke()
        releaseThermal = null
        registry.remove(name)
    }

    private fun evaluate() {
        if (closed) return
        val o = overrides.value
        val m = o.motion ?: motion.value
        val s = settings.value
        val input = PolicyInput(
            motion = m,
            settingOn = s.animateWhenParked,
            thermal = thermal.state.value.level,
            visible = visible,
            weatherKey = weatherKey,
        )
        val t = now()
        val decision = policy.update(input, t)
        apply(decision)
        val status = LiveStatus(
            decision, m, o.motion != null, s.animateWhenParked, visible, policy.animatedMs(t), policy.nextDeadline(),
        )
        _status.value = status
        registry.publish(name, status)
        deadlineJob?.cancel()
        val deadline = policy.nextDeadline() ?: return
        deadlineJob = scope.launch {
            delay((deadline - now()).coerceAtLeast(0) + 1)
            evaluate()
        }
    }
}
