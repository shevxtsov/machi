package app.machi.data.car

import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.Mileage
import androidx.car.app.hardware.info.Model
import androidx.car.app.hardware.info.Speed
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.machi.data.diagnostics.CarDiagnosticsRecord
import app.machi.data.diagnostics.DiagnosticsStore
import app.machi.data.diagnostics.FieldRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What screens need from the car. An interface so screens can be tested with fakes. */
interface CarDataSource {
    val snapshot: StateFlow<CarSnapshot>
    val motion: StateFlow<MotionState>

    /** How the host delivers speed (diagnostics, OPEN_QUESTIONS №11). */
    val speedDelivery: StateFlow<SpeedDelivery> get() = NO_DELIVERY_INFO

    /** Screens call this on ON_START and [release] on ON_STOP; listeners run while anyone holds it. */
    fun acquire()
    fun release()
}

private val NO_DELIVERY_INFO: StateFlow<SpeedDelivery> = MutableStateFlow(SpeedDelivery.NONE)

fun CarDataSource.bindTo(lifecycle: Lifecycle) {
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = acquire()
        override fun onStop(owner: LifecycleOwner) = release()
    })
}

/**
 * Wrapper over CarInfo (speed, energy level, mileage, model). Lives in the Session scope
 * because it needs the CarContext. Works with any subset of fields: every field carries its
 * own status, and missing permissions turn into NO_PERMISSION instead of crashing.
 */
class CarDataRepository(
    private val carContext: CarContext,
    private val diagnosticsStore: DiagnosticsStore,
    private val scope: CoroutineScope,
) : CarDataSource {

    private val _snapshot = MutableStateFlow(CarSnapshot())
    override val snapshot: StateFlow<CarSnapshot> = _snapshot.asStateFlow()

    private val detector = MotionDetector()
    private val _motion = MutableStateFlow(MotionState.UNKNOWN)
    override val motion: StateFlow<MotionState> = _motion.asStateFlow()
    private val _speedDelivery = MutableStateFlow(SpeedDelivery.NONE)
    override val speedDelivery: StateFlow<SpeedDelivery> = _speedDelivery.asStateFlow()
    private var motionTimer: Job? = null

    private val executor = ContextCompat.getMainExecutor(carContext)
    private val carInfo: CarInfo? by lazy {
        runCatching { carContext.getCarService(CarHardwareManager::class.java).carInfo }
            .onFailure { Log.w(TAG, "CarInfo not available", it) }
            .getOrNull()
    }

    private var holders = 0
    private var modelRequested = false
    private var diagnosticsJob: Job? = null
    private var diagnosticsSaved = false
    private val subscribed = mutableSetOf<Group>()

    private enum class Group(val permission: String?) {
        SPEED(PERMISSION_SPEED),
        ENERGY(PERMISSION_FUEL),
        MILEAGE(PERMISSION_MILEAGE),
    }

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        _snapshot.update {
            it.copy(
                rawSpeedMps = speed.rawSpeedMetersPerSecond.toField(),
                displaySpeedMps = speed.displaySpeedMetersPerSecond.toField(),
                speedDisplayUnit = speed.speedDisplayUnit.toField(),
            )
        }
        updateMotion(fromSample = true)
        maybeSaveDiagnostics()
    }

    private val energyListener = OnCarDataAvailableListener<EnergyLevel> { energy ->
        _snapshot.update {
            it.copy(
                fuelPercent = energy.fuelPercent.toField(),
                energyIsLow = energy.energyIsLow.toField(),
                rangeRemainingMeters = energy.rangeRemainingMeters.toField(),
                energyDistanceUnit = energy.distanceDisplayUnit.toField(),
            )
        }
        maybeSaveDiagnostics()
    }

    private val mileageListener = OnCarDataAvailableListener<Mileage> { mileage ->
        _snapshot.update {
            it.copy(
                odometerMeters = mileage.odometerMeters.toField(),
                mileageDistanceUnit = mileage.distanceDisplayUnit.toField(),
            )
        }
        maybeSaveDiagnostics()
    }

    private val modelListener = OnCarDataAvailableListener<Model> { model ->
        _snapshot.update {
            it.copy(
                manufacturer = model.manufacturer.toField(),
                modelName = model.name.toField(),
                modelYear = model.year.toField(),
            )
        }
    }

    override fun acquire() {
        if (holders++ == 0) subscribe()
    }

    override fun release() {
        if (holders == 0) return
        if (--holders == 0) unsubscribe()
    }

    private fun subscribe() {
        val info = carInfo
        for (group in Group.entries) {
            if (!hasPermission(group.permission)) {
                markGroup(group, FieldStatus.NO_PERMISSION)
                continue
            }
            if (info == null) {
                markGroup(group, FieldStatus.UNIMPLEMENTED)
                continue
            }
            try {
                when (group) {
                    Group.SPEED -> info.addSpeedListener(executor, speedListener)
                    Group.ENERGY -> info.addEnergyLevelListener(executor, energyListener)
                    Group.MILEAGE -> info.addMileageListener(executor, mileageListener)
                }
                subscribed += group
            } catch (e: SecurityException) {
                Log.w(TAG, "No permission for $group", e)
                markGroup(group, FieldStatus.NO_PERMISSION)
            } catch (e: Exception) {
                Log.w(TAG, "Host cannot provide $group", e)
                markGroup(group, FieldStatus.UNIMPLEMENTED)
            }
        }
        if (!modelRequested && info != null) {
            modelRequested = true
            runCatching { info.fetchModel(executor, modelListener) }
                .onFailure { Log.w(TAG, "fetchModel failed", it) }
        }
        if (!diagnosticsSaved && diagnosticsJob == null) {
            diagnosticsJob = scope.launch {
                delay(DIAGNOSTICS_WAIT_MS)
                saveDiagnostics()
            }
        }
        maybeSaveDiagnostics()
    }

    private fun unsubscribe() {
        val info = carInfo
        if (info != null) {
            for (group in subscribed) {
                runCatching {
                    when (group) {
                        Group.SPEED -> info.removeSpeedListener(speedListener)
                        Group.ENERGY -> info.removeEnergyLevelListener(energyListener)
                        Group.MILEAGE -> info.removeMileageListener(mileageListener)
                    }
                }.onFailure { Log.w(TAG, "remove $group listener failed", it) }
            }
        }
        subscribed.clear()
        motionTimer?.cancel()
        // Nobody listens any more: the last speed says nothing about now (UNKNOWN = moving).
        detector.reset()
        _motion.value = MotionState.UNKNOWN
    }

    private fun markGroup(group: Group, status: FieldStatus) {
        val f = CarField<Nothing>(status = status, timestampMs = SystemClock.elapsedRealtime())
        _snapshot.update {
            when (group) {
                Group.SPEED -> it.copy(
                    rawSpeedMps = f.cast(), displaySpeedMps = f.cast(), speedDisplayUnit = f.cast(),
                )
                Group.ENERGY -> it.copy(
                    fuelPercent = f.cast(), energyIsLow = f.cast(),
                    rangeRemainingMeters = f.cast(), energyDistanceUnit = f.cast(),
                )
                Group.MILEAGE -> it.copy(odometerMeters = f.cast(), mileageDistanceUnit = f.cast())
            }
        }
    }

    private fun updateMotion(fromSample: Boolean) {
        val now = SystemClock.elapsedRealtime()
        _motion.value = if (fromSample) detector.onSpeed(_snapshot.value.rawSpeedMps, now) else detector.evaluate(now)
        _speedDelivery.value = detector.delivery
        motionTimer?.cancel()
        val deadline = detector.nextDeadline() ?: return
        motionTimer = scope.launch {
            delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 1)
            updateMotion(fromSample = false)
        }
    }

    private fun maybeSaveDiagnostics() {
        if (!diagnosticsSaved && _snapshot.value.allGroupsReported) saveDiagnostics()
    }

    /** First status of every field at session start → logcat and DataStore. */
    private fun saveDiagnostics() {
        if (diagnosticsSaved) return
        diagnosticsSaved = true
        diagnosticsJob?.cancel()
        val s = _snapshot.value
        val fields = listOf(
            "rawSpeedMetersPerSecond" to s.rawSpeedMps,
            "displaySpeedMetersPerSecond" to s.displaySpeedMps,
            "speedDisplayUnit" to s.speedDisplayUnit,
            "fuelPercent" to s.fuelPercent,
            "energyIsLow" to s.energyIsLow,
            "rangeRemainingMeters" to s.rangeRemainingMeters,
            "distanceDisplayUnit (energy)" to s.energyDistanceUnit,
            "odometerMeters" to s.odometerMeters,
            "distanceDisplayUnit (mileage)" to s.mileageDistanceUnit,
            "manufacturer" to s.manufacturer,
            "name" to s.modelName,
            "year" to s.modelYear,
        ).map { (name, f) -> FieldRecord(name, f.status.name, f.value?.toString()) }
        val record = CarDiagnosticsRecord(System.currentTimeMillis(), carApiLevel(), fields)
        fields.forEach { Log.i(TAG, "CarInfo ${it.name}: ${it.status} ${it.value ?: ""}") }
        scope.launch {
            runCatching { diagnosticsStore.saveCarDiagnostics(record) }
                .onFailure { Log.w(TAG, "Cannot save diagnostics", it) }
        }
    }

    fun carApiLevel(): Int = runCatching { carContext.carAppApiLevel }.getOrDefault(0)

    private fun hasPermission(permission: String?): Boolean = permission == null ||
        ContextCompat.checkSelfPermission(carContext, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "CarDataRepository"
        const val DIAGNOSTICS_WAIT_MS = 3_000L
        const val PERMISSION_SPEED = "com.google.android.gms.permission.CAR_SPEED"
        const val PERMISSION_FUEL = "com.google.android.gms.permission.CAR_FUEL"
        const val PERMISSION_MILEAGE = "com.google.android.gms.permission.CAR_MILEAGE"
    }
}

@Suppress("UNCHECKED_CAST")
private fun <T> CarField<Nothing>.cast(): CarField<T> = this as CarField<T>

private fun <T> CarValue<T>.toField(): CarField<T> = CarField(
    value = value,
    status = when (status) {
        CarValue.STATUS_SUCCESS -> FieldStatus.SUCCESS
        CarValue.STATUS_UNAVAILABLE -> FieldStatus.UNAVAILABLE
        CarValue.STATUS_UNIMPLEMENTED -> FieldStatus.UNIMPLEMENTED
        else -> FieldStatus.UNKNOWN
    },
    timestampMs = timestampMillis,
)
