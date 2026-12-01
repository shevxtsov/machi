package app.machi.render

import app.machi.data.car.MotionState

/** How frames are produced: one per event (default, always while driving) or a steady loop while parked. */
enum class FrameMode { ON_DEMAND, ANIMATED }

/** Why the scene is not animated right now, in the order the policy checks them. */
enum class StillReason(val text: String) {
    MOVING("едем"),
    NO_SPEED("нет данных о скорости"),
    SETTING_OFF("выключена в настройках"),
    HOT("телефон нагрелся"),
    BATTERY("батарея < 20 % без зарядки"),
    NOT_VISIBLE("экран не виден"),
    TIME_LIMIT("10 минут анимации — пауза до следующей остановки или смены погоды"),
}

/** What the renderer should do: the frame mode, its rate and the quality level. */
data class LiveDecision(
    val mode: FrameMode = FrameMode.ON_DEMAND,
    /** Frames per second while [FrameMode.ANIMATED]; 0 otherwise. */
    val fps: Int = 0,
    /** Effective thermal level (decides the post-processing quality in both modes). */
    val thermal: ThermalLevel = ThermalLevel.NORMAL,
    /** Null while animated. */
    val reason: StillReason? = StillReason.NO_SPEED,
) {
    val animated: Boolean get() = mode == FrameMode.ANIMATED
}

/** Inputs of [AnimationPolicy.update]. */
data class PolicyInput(
    val motion: MotionState,
    /** Settings → "Анимация на стоянке". */
    val settingOn: Boolean,
    val thermal: ThermalLevel,
    val visible: Boolean,
    /** Anything that identifies the current weather; a change ends the 10-minute pause. */
    val weatherKey: Any? = null,
)

/**
 * When the scene may animate (spec: "Режимы кадров", "Производительность и нагрев"). Pure.
 *
 * ANIMATED only when all hold: the car is STOPPED (the detector needs 5 s below 1 km/h),
 * the setting is on, the ThermalGovernor allows it (NORMAL 30 fps, WARM 20 fps; HOT and
 * BATTERY are static only) and the screen is visible. MOVING or UNKNOWN switch to ON_DEMAND
 * in the same update — the caller calls [update] synchronously from the speed listener.
 *
 * After 10 minutes of animation the scene pauses until the next stop (STOPPED again after
 * anything else) or a change of weather. The 10 minutes count animated time since that stop:
 * hiding the screen or a hot spell interrupts the animation but does not restart the count.
 */
class AnimationPolicy(
    private val maxAnimatedMs: Long = MAX_ANIMATED_MS,
) {
    private var lastMotion: MotionState? = null
    private var lastWeatherKey: Any? = null
    private var animatedMs = 0L
    private var animatingSinceMs: Long? = null
    private var paused = false

    var decision: LiveDecision = LiveDecision()
        private set

    /** Animated time counted towards the 10-minute limit. */
    fun animatedMs(nowMs: Long): Long = animatedMs + (animatingSinceMs?.let { nowMs - it } ?: 0L)

    fun update(input: PolicyInput, nowMs: Long): LiveDecision {
        // Bank the animated time so far.
        animatingSinceMs?.let {
            animatedMs += (nowMs - it).coerceAtLeast(0)
            animatingSinceMs = nowMs
        }
        val newStop = input.motion == MotionState.STOPPED && lastMotion != MotionState.STOPPED
        val newWeather = lastWeatherKey != null && input.weatherKey != lastWeatherKey
        if (newStop || newWeather) {
            animatedMs = 0L
            paused = false
            if (animatingSinceMs != null) animatingSinceMs = nowMs
        }
        lastMotion = input.motion
        lastWeatherKey = input.weatherKey
        if (animatedMs >= maxAnimatedMs) paused = true

        val reason = when {
            input.motion == MotionState.MOVING -> StillReason.MOVING
            input.motion == MotionState.UNKNOWN -> StillReason.NO_SPEED
            !input.settingOn -> StillReason.SETTING_OFF
            input.thermal == ThermalLevel.HOT -> StillReason.HOT
            input.thermal == ThermalLevel.BATTERY -> StillReason.BATTERY
            !input.visible -> StillReason.NOT_VISIBLE
            paused -> StillReason.TIME_LIMIT
            else -> null
        }
        decision = if (reason == null) {
            if (animatingSinceMs == null) animatingSinceMs = nowMs
            LiveDecision(FrameMode.ANIMATED, fpsFor(input.thermal), input.thermal, null)
        } else {
            animatingSinceMs = null
            LiveDecision(FrameMode.ON_DEMAND, 0, input.thermal, reason)
        }
        return decision
    }

    /** When the 10-minute limit ends the current animation, or null when nothing is pending. */
    fun nextDeadline(): Long? = animatingSinceMs?.let { it + (maxAnimatedMs - animatedMs).coerceAtLeast(0) }

    companion object {
        const val MAX_ANIMATED_MS = 10 * 60_000L
        const val FPS_NORMAL = 30
        const val FPS_WARM = 20

        fun fpsFor(level: ThermalLevel): Int = if (level == ThermalLevel.WARM) FPS_WARM else FPS_NORMAL
    }
}
