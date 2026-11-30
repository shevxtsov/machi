package app.machi.data.car

/**
 * Status of one CarInfo field. The first four mirror CarValue; the rest are ours:
 * PENDING — nothing received yet, NO_PERMISSION — the user did not grant access.
 */
enum class FieldStatus { SUCCESS, UNAVAILABLE, UNIMPLEMENTED, UNKNOWN, PENDING, NO_PERMISSION }

/** One value from the car with its status and time (SystemClock.elapsedRealtime base). */
data class CarField<T>(
    val value: T? = null,
    val status: FieldStatus = FieldStatus.PENDING,
    val timestampMs: Long = 0L,
) {
    val isSuccess: Boolean get() = status == FieldStatus.SUCCESS && value != null

    /** Value only when the car marked it valid. */
    val valid: T? get() = if (isSuccess) value else null

    /** The car will never send it in this session: the card is removed. */
    val isAbsent: Boolean get() = status == FieldStatus.UNIMPLEMENTED || status == FieldStatus.NO_PERMISSION
}

/** Everything the car has told us so far. Each listener updates its own group. */
data class CarSnapshot(
    val rawSpeedMps: CarField<Float> = CarField(),
    val displaySpeedMps: CarField<Float> = CarField(),
    val speedDisplayUnit: CarField<Int> = CarField(),
    val fuelPercent: CarField<Float> = CarField(),
    val energyIsLow: CarField<Boolean> = CarField(),
    val rangeRemainingMeters: CarField<Float> = CarField(),
    val energyDistanceUnit: CarField<Int> = CarField(),
    val odometerMeters: CarField<Float> = CarField(),
    val mileageDistanceUnit: CarField<Int> = CarField(),
    val manufacturer: CarField<String> = CarField(),
    val modelName: CarField<String> = CarField(),
    val modelYear: CarField<Int> = CarField(),
) {
    /** All three listeners have reported at least once (the card set can be fixed). */
    val allGroupsReported: Boolean
        get() = rawSpeedMps.status != FieldStatus.PENDING &&
            fuelPercent.status != FieldStatus.PENDING &&
            odometerMeters.status != FieldStatus.PENDING
}
