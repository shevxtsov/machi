package app.machi.car

import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.hardware.common.CarUnit
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.machi.R
import app.machi.data.car.CarDataSource
import app.machi.data.car.CarField
import app.machi.data.car.CarSnapshot
import app.machi.data.car.MotionState
import app.machi.data.car.SpeedDelivery
import app.machi.data.car.bindTo
import app.machi.data.weather.LocationSource
import app.machi.data.weather.WeatherState
import app.machi.data.weather.WeatherStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The first screen to open in a new car: what CarInfo actually delivers (status, last value,
 * its age), the Car API level, the last weather request, motion and thermal state.
 * Fixed set of rows, so updates are refreshes and do not count as new steps.
 */
class DiagnosticsScreen(
    carContext: CarContext,
    private val carData: CarDataSource,
    private val weather: StateFlow<WeatherState?>,
    private val weatherStatus: StateFlow<WeatherStatus>,
    private val carApiLevel: () -> Int,
    private val thermalStatus: () -> String,
    /** Live mode (M5): animated or why not. */
    private val liveStatus: () -> String = { "—" },
) : Screen(carContext) {

    data class Line(val titleRes: Int, val text1: String, val text2: String?)

    private val refresher = ScreenRefresher<List<Line>>(this)
    private var job: Job? = null
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    init {
        carData.bindTo(lifecycle)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                val seconds = flow {
                    while (true) {
                        emit(Unit)
                        delay(1_000L)
                    }
                }
                job = lifecycleScope.launch {
                    combine(carData.snapshot, carData.motion, weather, weatherStatus, seconds) { s, m, w, ws, _ ->
                        lines(s, m, carData.speedDelivery.value, w, ws)
                    }.collect { refresher.submit(it) }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                job?.cancel()
                refresher.cancel()
            }
        })
    }

    private fun lines(
        s: CarSnapshot,
        motion: MotionState,
        delivery: SpeedDelivery,
        w: WeatherState?,
        ws: WeatherStatus,
    ): List<Line> {
        val now = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val unit = when (s.speedDisplayUnit.valid) {
            CarUnit.MILES_PER_HOUR -> "миль/ч"
            CarUnit.KILOMETERS_PER_HOUR -> "км/ч"
            CarUnit.METERS_PER_SEC -> "м/с"
            null -> "—"
            else -> "код ${s.speedDisplayUnit.valid}"
        }
        val model = listOfNotNull(s.manufacturer.valid, s.modelName.valid, s.modelYear.valid?.toString())
            .joinToString(" ").ifEmpty { "модель: ${s.modelName.status}" }
        val weatherLine1 = ws.lastAttemptAtEpochMs?.let { at ->
            val result = when {
                ws.inFlight -> "идёт запрос"
                ws.lastError != null -> "ошибка: ${ws.lastError}"
                else -> "ок"
            }
            "запрос ${timeFormat.format(Date(at))} · $result"
        } ?: "запросов не было"
        val source = when (ws.location?.source) {
            LocationSource.DEVICE -> "здесь"
            LocationSource.SCENE_CITY -> "город сцены"
            LocationSource.SCENE_CITY_FALLBACK -> "город сцены (нет геолокации)"
            null -> "точка неизвестна"
        }
        val weatherLine2 = "$source · " + (w?.let { "данные ${CardFormatter.age(it.ageMs(nowWall))} назад" } ?: "кэша нет")
        return listOf(
            Line(
                R.string.diag_speed,
                "raw: " + field(s.rawSpeedMps, now) { "%.1f м/с".format(Locale.US, it) },
                "display: " + field(s.displaySpeedMps, now) { "%.1f м/с".format(Locale.US, it) } + " · ед.: $unit",
            ),
            Line(
                R.string.diag_energy,
                "fuel: " + field(s.fuelPercent, now) { "%.0f %%".format(Locale.US, it) } +
                    " · low: " + (s.energyIsLow.valid?.let { if (it) "да" else "нет" } ?: s.energyIsLow.status.name),
                "range: " + field(s.rangeRemainingMeters, now) { "%.0f км".format(Locale.US, it / 1000f) },
            ),
            Line(
                R.string.diag_mileage,
                "odometer: " + field(s.odometerMeters, now) { "%.0f км".format(Locale.US, it / 1000f) },
                null,
            ),
            Line(R.string.diag_car, model, "Car API ${carApiLevel()}"),
            Line(
                R.string.diag_state,
                "движение: ${motion.name} · ${DiagnosticsText.delivery(delivery)}",
                "${liveStatus()} · ${thermalStatus()}",
            ),
            Line(R.string.diag_weather, weatherLine1, weatherLine2),
        )
    }

    private fun <T> field(f: CarField<T>, nowElapsed: Long, format: (T) -> String): String {
        val value = f.value
        val age = if (f.timestampMs > 0) " · ${((nowElapsed - f.timestampMs) / 1000).coerceAtLeast(0)} с" else ""
        return if (value != null) "${f.status.name} · ${format(value)}$age" else "${f.status.name}$age"
    }

    override fun onGetTemplate(): Template {
        val limit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6)
        val list = ItemList.Builder()
        val lines = refresher.shown
        if (lines == null) {
            return ListTemplate.Builder().setHeader(header()).setLoading(true).build()
        }
        lines.take(limit).forEach { line ->
            val row = Row.Builder().setTitle(carContext.getString(line.titleRes)).addText(line.text1)
            line.text2?.let { row.addText(it) }
            list.addItem(row.build())
        }
        return ListTemplate.Builder().setHeader(header()).setSingleList(list.build()).build()
    }

    private fun header() = Header.Builder()
        .setTitle(carContext.getString(R.string.diag_title))
        .setStartHeaderAction(Action.BACK)
        .build()
}
