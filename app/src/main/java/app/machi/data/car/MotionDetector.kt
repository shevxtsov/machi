package app.machi.data.car

/** UNKNOWN is treated exactly like MOVING everywhere: no animation, static frames only. */
enum class MotionState { MOVING, STOPPED, UNKNOWN }

/** How the host delivers speed, as far as this session has seen (OPEN_QUESTIONS №11, M5). */
enum class SpeedDelivery {
    /** No valid sample yet. */
    NONE,

    /** Samples arrive only when the speed changes: a single stop sample has been seen so far. */
    ON_CHANGE,

    /** The host has sent two stop samples in a row: it streams, so the strict 3 s rule applies. */
    STREAM,
}

/**
 * Derives driving/parked from `rawSpeedMetersPerSecond`.
 *
 * - The source counts only with status SUCCESS and age < 3 s; otherwise → UNKNOWN.
 * - Faster than 3 km/h → MOVING at once.
 * - Slower than 1 km/h for 5 s in a row → STOPPED.
 * - Between 1 and 3 km/h the previous state holds (hysteresis); from UNKNOWN it becomes MOVING.
 *
 * One exception to the age rule (OPEN_QUESTIONS №11): a host that sends the speed only when it
 * changes sends one stop sample and then nothing while the car stands. Such a stop sample stays
 * valid for up to [stopTrustMs] — but only while the host has never sent two stop samples in a
 * row. A host that does ([SpeedDelivery.STREAM]) has shown that it streams, and from then on
 * every sample expires after 3 s as the spec says. Any new sample faster than 3 km/h is MOVING
 * at once, any status other than SUCCESS is UNKNOWN at once, and so is no data at all.
 *
 * Pure and clock-driven: call [onSpeed] for every sample and [evaluate] when [nextDeadline] passes.
 */
class MotionDetector(
    private val maxAgeMs: Long = 3_000L,
    private val moveKmh: Float = 3f,
    private val stopKmh: Float = 1f,
    private val stopHoldMs: Long = 5_000L,
    /** How long a lone stop sample from a host that sends on change is trusted. */
    private val stopTrustMs: Long = 10 * 60_000L,
) {
    private var sampleKmh: Float? = null
    private var sampleAtMs: Long = 0L
    private var lowSinceMs: Long? = null

    /** Stop samples in a row (with distinct timestamps) since the last faster sample. */
    private var stopSamplesInRow = 0
    private var streaming = false

    var state: MotionState = MotionState.UNKNOWN
        private set

    val delivery: SpeedDelivery
        get() = when {
            streaming -> SpeedDelivery.STREAM
            sampleKmh == null && stopSamplesInRow == 0 -> SpeedDelivery.NONE
            else -> SpeedDelivery.ON_CHANGE
        }

    /** The current state rests on a stop sample older than the 3 s age limit (trusted, see the class doc). */
    fun trustingOldStop(nowMs: Long): Boolean =
        sampleKmh != null && nowMs - sampleAtMs >= maxAgeMs && isTrustedStop(nowMs)

    fun sampleAgeMs(nowMs: Long): Long? = if (sampleKmh == null) null else (nowMs - sampleAtMs).coerceAtLeast(0)

    fun onSpeed(field: CarField<Float>, nowMs: Long): MotionState {
        val mps = field.valid
        if (mps == null) {
            sampleKmh = null
            lowSinceMs = null
            stopSamplesInRow = 0
        } else {
            val kmh = mps * 3.6f
            val ts = if (field.timestampMs > 0) field.timestampMs else nowMs
            val repeat = sampleKmh != null && ts == sampleAtMs
            if (kmh < stopKmh) {
                // The same value delivered again (e.g. on re-subscribe) does not count as streaming.
                if (!repeat) stopSamplesInRow++
                if (stopSamplesInRow >= 2) streaming = true
                if (lowSinceMs == null) lowSinceMs = ts
            } else {
                stopSamplesInRow = 0
                lowSinceMs = null
            }
            sampleKmh = kmh
            sampleAtMs = ts
        }
        return evaluate(nowMs)
    }

    fun evaluate(nowMs: Long): MotionState {
        val kmh = sampleKmh
        val fresh = kmh != null && (nowMs - sampleAtMs < maxAgeMs || isTrustedStop(nowMs))
        state = when {
            kmh == null || !fresh -> {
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

    /** Listener removed: nothing is known any more. */
    fun reset() {
        sampleKmh = null
        lowSinceMs = null
        stopSamplesInRow = 0
        state = MotionState.UNKNOWN
    }

    /** The earliest time at which [evaluate] may give a different answer, or null. */
    fun nextDeadline(): Long? {
        val kmh = sampleKmh ?: return null
        val trusted = !streaming && kmh < stopKmh
        val stale = sampleAtMs + if (trusted) stopTrustMs else maxAgeMs
        val stop = lowSinceMs?.takeIf { state != MotionState.STOPPED }?.plus(stopHoldMs)
        return if (stop != null) minOf(stale, stop) else stale
    }

    private fun isTrustedStop(nowMs: Long): Boolean {
        val kmh = sampleKmh ?: return false
        return !streaming && kmh < stopKmh && nowMs - sampleAtMs < stopTrustMs
    }
}
