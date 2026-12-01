package app.machi.render

/** PowerManager.THERMAL_STATUS_* values (API 29), kept here so the governor stays pure. */
object ThermalStatus {
    const val NONE = 0
    const val LIGHT = 1
    const val MODERATE = 2
    const val SEVERE = 3
    const val CRITICAL = 4
    const val EMERGENCY = 5
    const val SHUTDOWN = 6

    fun name(status: Int?): String = when (status) {
        NONE -> "NONE"
        LIGHT -> "LIGHT"
        MODERATE -> "MODERATE"
        SEVERE -> "SEVERE"
        CRITICAL -> "CRITICAL"
        EMERGENCY -> "EMERGENCY"
        SHUTDOWN -> "SHUTDOWN"
        else -> "?"
    }
}

/** What the phone says about heat and power. Null = not known (yet). */
data class ThermalReading(
    val status: Int? = null,
    /** getThermalHeadroom(10): 1.0 = throttling expected in 10 s; NaN/null when unsupported (API 29). */
    val headroom: Float? = null,
    val batteryPercent: Int? = null,
    val charging: Boolean? = null,
    val batteryTempC: Float? = null,
)

/**
 * Heat and battery → quality level (spec table, pure and clock-driven):
 *
 * | Level   | Condition                                          |
 * |---------|----------------------------------------------------|
 * | NORMAL  | status NONE or LIGHT, headroom < 0.7               |
 * | WARM    | status MODERATE or headroom ≥ 0.7                  |
 * | HOT     | status SEVERE or above, or headroom ≥ 0.9          |
 * | BATTERY | not charging and below 20 % (HOT still wins)       |
 *
 * Going up is immediate. Going down waits for 2 minutes of calm: the raw level has to stay
 * below the current one for [calmMs] in a row; then the level drops to the highest raw level
 * seen during that calm stretch, and the next step down needs another 2 minutes. Call
 * [update] on every reading and again at [nextDeadline].
 */
class ThermalGovernor(private val calmMs: Long = CALM_MS) {

    var level: ThermalLevel = ThermalLevel.NORMAL
        private set

    private var calmSinceMs: Long? = null
    private var calmPeak: ThermalLevel = ThermalLevel.NORMAL
    private var lastRaw: ThermalLevel = ThermalLevel.NORMAL

    fun update(reading: ThermalReading, nowMs: Long): ThermalLevel = step(rawLevel(reading), nowMs)

    /** Re-check a pending step down without a new reading. */
    fun evaluate(nowMs: Long): ThermalLevel = step(lastRaw, nowMs)

    private fun step(raw: ThermalLevel, nowMs: Long): ThermalLevel {
        lastRaw = raw
        if (raw.severity >= level.severity) {
            level = raw
            calmSinceMs = null
            return level
        }
        val since = calmSinceMs
        if (since == null) {
            calmSinceMs = nowMs
            calmPeak = raw
        } else {
            if (raw.severity > calmPeak.severity) calmPeak = raw
            if (nowMs - since >= calmMs) {
                level = calmPeak
                // Still calmer than the new level? The next step down starts its own 2 minutes.
                calmSinceMs = if (raw.severity < level.severity) nowMs else null
                calmPeak = raw
            }
        }
        return level
    }

    /** When a pending step down may happen, or null. */
    fun nextDeadline(): Long? = calmSinceMs?.plus(calmMs)

    companion object {
        const val CALM_MS = 2 * 60_000L
        const val WARM_HEADROOM = 0.7f
        const val HOT_HEADROOM = 0.9f
        const val LOW_BATTERY_PERCENT = 20

        fun rawLevel(r: ThermalReading): ThermalLevel {
            val status = r.status ?: ThermalStatus.NONE
            val headroom = r.headroom?.takeUnless { it.isNaN() } ?: 0f
            val heat = when {
                status >= ThermalStatus.SEVERE || headroom >= HOT_HEADROOM -> ThermalLevel.HOT
                status == ThermalStatus.MODERATE || headroom >= WARM_HEADROOM -> ThermalLevel.WARM
                else -> ThermalLevel.NORMAL
            }
            val lowBattery = r.charging == false && (r.batteryPercent ?: 100) < LOW_BATTERY_PERCENT
            return if (lowBattery && ThermalLevel.BATTERY.severity > heat.severity) ThermalLevel.BATTERY else heat
        }
    }
}
