package app.machi.data.car

/** UNKNOWN is treated exactly like MOVING everywhere: no animation, static frames only. */
enum class MotionState { MOVING, STOPPED, UNKNOWN }

/**
 * Derives driving/parked from `rawSpeedMetersPerSecond`.
 *
 * - The source counts only with status SUCCESS and age < 3 s; otherwise → UNKNOWN.
 * - Faster than 3 km/h → MOVING at once.
 * - Slower than 1 km/h for 5 s in a row → STOPPED.
 * - Between 1 and 3 km/h the previous state holds (hysteresis); from UNKNOWN it becomes MOVING.
 *
 * Pure and clock-driven: call [onSpeed] for every sample and [evaluate] when [nextDeadline] passes.
 */
class MotionDetector(
    private val maxAgeMs: Long = 3_000L,
    private val moveKmh: Float = 3f,
    private val stopKmh: Float = 1f,
    private val stopHoldMs: Long = 5_000L,
) {
    private var sampleKmh: Float? = null
    private var sampleAtMs: Long = 0L
    private var lowSinceMs: Long? = null

    var state: MotionState = MotionState.UNKNOWN
        private set

    fun onSpeed(field: CarField<Float>, nowMs: Long): MotionState {
        val mps = field.valid
        if (mps == null) {
            sampleKmh = null
            lowSinceMs = null
        } else {
            val kmh = mps * 3.6f
            val ts = if (field.timestampMs > 0) field.timestampMs else nowMs
            sampleKmh = kmh
            sampleAtMs = ts
            if (kmh < stopKmh) {
                if (lowSinceMs == null) lowSinceMs = ts
            } else {
                lowSinceMs = null
            }
        }
        return evaluate(nowMs)
    }

    fun evaluate(nowMs: Long): MotionState {
        val kmh = sampleKmh
        state = when {
            kmh == null || nowMs - sampleAtMs >= maxAgeMs -> {
                lowSinceMs = null
                MotionState.UNKNOWN
            }
            kmh > moveKmh -> MotionState.MOVING
            kmh < stopKmh -> {
                val since = lowSinceMs ?: nowMs
                if (nowMs - since >= stopHoldMs) MotionState.STOPPED
                else if (state == MotionState.UNKNOWN) MotionState.UNKNOWN else state
            }
            else -> if (state == MotionState.UNKNOWN) MotionState.MOVING else state
        }
        return state
    }

    /** The earliest time at which [evaluate] may give a different answer, or null. */
    fun nextDeadline(): Long? {
        if (sampleKmh == null) return null
        val stale = sampleAtMs + maxAgeMs
        val stop = lowSinceMs?.takeIf { state != MotionState.STOPPED }?.plus(stopHoldMs)
        return if (stop != null) minOf(stale, stop) else stale
    }
}
