package app.machi.render

import app.machi.scene.Precip

/** Length of every parked transition (spec: "на стоянке переходы плавные, за 3 с"). */
const val TRANSITION_MS = 3_000L

/** Smoothstep: soft start and end, so nothing starts or stops with a jerk. */
fun ease(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/**
 * A value that moves linearly towards its target over [durationMs] while animated and jumps
 * there in static frames ([snap]). [value] is linear; use [eased] for what is shown.
 */
class Ramp(initial: Float, private val durationMs: Long = TRANSITION_MS) {
    var value: Float = initial
        private set
    var target: Float = initial

    val eased: Float get() = ease(value)
    val settled: Boolean get() = value == target

    /** Moves towards the target; returns true when the value changed. */
    fun step(dtMs: Long): Boolean {
        if (value == target) return false
        val d = dtMs.toFloat() / durationMs
        value = if (value < target) minOf(target, value + d) else maxOf(target, value - d)
        return true
    }

    fun snap(): Boolean {
        if (value == target) return false
        value = target
        return true
    }
}

/**
 * Rain and snow particles: which kind is shown and how strongly. While animated the layer fades
 * in over 3 s, out over 3 s, and a change of kind fades the old one out before the new one comes
 * in; in static frames particles are never shown (spec: only in ANIMATED).
 */
class PrecipFader(private val durationMs: Long = TRANSITION_MS) {
    var kind: Precip = Precip.NONE
        private set
    var level: Float = 0f
        private set
    private var target: Precip = Precip.NONE

    /** The particle mesh belongs in the scene. */
    val visible: Boolean get() = kind != Precip.NONE && level > 0f

    /** Eased opacity of the layer. */
    val intensity: Float get() = ease(level)

    fun setTarget(p: Precip) {
        target = p
    }

    /** Returns true when anything changed. */
    fun step(dtMs: Long, animated: Boolean): Boolean {
        val oldKind = kind
        val oldLevel = level
        if (!animated) {
            level = 0f
            kind = target
            return oldKind != kind || oldLevel != level
        }
        val d = dtMs.toFloat() / durationMs
        if (kind == target || kind == Precip.NONE || level == 0f) {
            kind = target
            level = if (target == Precip.NONE) 0f else minOf(1f, level + d)
        } else {
            level = maxOf(0f, level - d)
            if (level == 0f) kind = target
        }
        return oldKind != kind || oldLevel != level
    }
}
