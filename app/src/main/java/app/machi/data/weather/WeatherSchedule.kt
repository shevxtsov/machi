package app.machi.data.weather

/**
 * When to ask Open-Meteo again. Pure policy, unit-tested.
 *
 * - no data yet → now;
 * - every 15 minutes (cache older than 15 min also means "now" right after start);
 * - the weather point moved more than 10 km since the last successful request → now;
 * - after a request failed even with retries, wait a full interval before trying again,
 *   so a dead network does not turn into a request every minute.
 */
class WeatherSchedule(
    val pollIntervalMs: Long = 15 * 60 * 1000L,
    val moveThresholdKm: Double = 10.0,
) {
    fun isDue(
        nowMs: Long,
        coordinates: Coordinates?,
        last: WeatherState?,
        lastFailureAtMs: Long?,
    ): Boolean {
        val failedAfterLastSuccess = lastFailureAtMs != null &&
            (last == null || lastFailureAtMs > last.fetchedAtEpochMs)
        if (failedAfterLastSuccess && nowMs - lastFailureAtMs < pollIntervalMs) return false
        if (last == null) return true
        if (coordinates != null && coordinates.distanceKm(last.coordinates) > moveThresholdKm) return true
        return nowMs - last.fetchedAtEpochMs >= pollIntervalMs
    }
}
