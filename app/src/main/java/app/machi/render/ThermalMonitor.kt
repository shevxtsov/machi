package app.machi.render

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import app.machi.settings.DebugOverrides
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the governor knows now, for the renderer, diagnostics and the heat log. */
data class ThermalSnapshot(
    val reading: ThermalReading = ThermalReading(),
    /** Level from the current reading alone. */
    val raw: ThermalLevel = ThermalLevel.NORMAL,
    /** Level with the 2-minute hold on the way down. */
    val governed: ThermalLevel = ThermalLevel.NORMAL,
    /** Debug override (debug builds only). */
    val override: ThermalLevel? = null,
) {
    /** What the renderer obeys. */
    val level: ThermalLevel get() = override ?: governed
}

/**
 * Android side of the [ThermalGovernor]: `PowerManager.currentThermalStatus` and
 * `addThermalStatusListener` (API 29), `getThermalHeadroom(10)` at most once per 10 s (API 30+;
 * on 29 without it), and `ACTION_BATTERY_CHANGED` (charge, charging, temperature).
 *
 * Runs only while someone holds it ([acquire]: a visible Android Auto screen or phone preview).
 * In debug builds it appends a line to the heat log once a minute (status, headroom, battery
 * temperature, frame modes); the phone app shows the file on the diagnostics tab.
 */
class ThermalMonitor(
    context: Context,
    private val scope: CoroutineScope,
    private val overrides: StateFlow<DebugOverrides>,
    private val live: LiveRegistry,
    val log: ThermalLog?,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val app = context.applicationContext
    private val power: PowerManager? = app.getSystemService(PowerManager::class.java)
    private val governor = ThermalGovernor()

    private val _state = MutableStateFlow(ThermalSnapshot())
    val state: StateFlow<ThermalSnapshot> = _state.asStateFlow()

    private var reading = ThermalReading()
    private var holders = 0
    private var jobs: List<Job> = emptyList()
    private var deadlineJob: Job? = null

    private val statusListener = PowerManager.OnThermalStatusChangedListener { status ->
        reading = reading.copy(status = status)
        update()
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            onBattery(intent)
        }
    }

    init {
        scope.launch {
            overrides.collect { update() }
        }
    }

    /** Start watching; call the returned function when no longer needed. */
    fun acquire(): () -> Unit {
        if (holders++ == 0) start()
        var released = false
        return {
            if (!released) {
                released = true
                if (--holders == 0) stop()
            }
        }
    }

    private fun start() {
        val pm = power
        if (pm != null) {
            reading = reading.copy(status = pm.currentThermalStatus)
            runCatching { pm.addThermalStatusListener(ContextCompat.getMainExecutor(app), statusListener) }
                .onFailure { Log.w(TAG, "No thermal status listener", it) }
        }
        ContextCompat.registerReceiver(
            app, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )?.let(::onBattery)
        val list = mutableListOf<Job>()
        if (pm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            list += scope.launch {
                while (isActive) {
                    val h = pm.getThermalHeadroom(HEADROOM_FORECAST_S)
                    reading = reading.copy(headroom = h.takeUnless { it.isNaN() })
                    update()
                    delay(HEADROOM_PERIOD_MS)
                }
            }
        }
        val log = log
        if (log != null) {
            list += scope.launch {
                while (isActive) {
                    log.append(ThermalLog.line(System.currentTimeMillis(), _state.value, live.modes.value))
                    delay(LOG_PERIOD_MS)
                }
            }
        }
        jobs = list
        update()
    }

    private fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        deadlineJob?.cancel()
        runCatching { power?.removeThermalStatusListener(statusListener) }
        runCatching { app.unregisterReceiver(batteryReceiver) }
    }

    private fun onBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        reading = reading.copy(
            batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
            batteryTempC = if (temp != Int.MIN_VALUE) temp / 10f else null,
        )
        update()
    }

    private fun update() {
        val t = now()
        val governed = governor.update(reading, t)
        val next = ThermalSnapshot(reading, ThermalGovernor.rawLevel(reading), governed, overrides.value.thermal)
        if (next.level != _state.value.level) Log.i(TAG, "level ${_state.value.level} → ${next.level} ($reading)")
        _state.value = next
        deadlineJob?.cancel()
        val deadline = governor.nextDeadline() ?: return
        if (holders == 0) return
        deadlineJob = scope.launch {
            delay((deadline - now()).coerceAtLeast(0) + 1)
            governor.evaluate(now())
            update()
        }
    }

    private companion object {
        const val TAG = "ThermalMonitor"
        const val HEADROOM_FORECAST_S = 10
        const val HEADROOM_PERIOD_MS = 10_000L
        const val LOG_PERIOD_MS = 60_000L
    }
}

/**
 * Heat log (debug builds): one line a minute while the app is visible, kept to the last
 * [MAX_LINES] lines. Lines are formatted by [line] (pure).
 */
class ThermalLog(val file: File) {
    private val _version = MutableStateFlow(0)

    /** Bumped after every write, so a screen showing the log knows when to read it again. */
    val version: StateFlow<Int> = _version.asStateFlow()

    suspend fun append(line: String) {
        withContext(Dispatchers.IO) {
            runCatching {
                file.appendText(line + "\n")
                if (file.length() > MAX_BYTES) {
                    val keep = file.readLines().takeLast(MAX_LINES / 2)
                    file.writeText(keep.joinToString("\n", postfix = "\n"))
                }
            }.onFailure { Log.w("ThermalLog", "Cannot write ${file.name}", it) }
        }
        _version.value++
    }

    suspend fun tail(n: Int): List<String> = withContext(Dispatchers.IO) {
        runCatching { if (file.exists()) file.readLines().takeLast(n) else emptyList() }.getOrDefault(emptyList())
    }

    suspend fun clear() {
        withContext(Dispatchers.IO) { runCatching { file.delete() } }
        _version.value++
    }

    companion object {
        const val FILE_NAME = "thermal_log.txt"
        const val MAX_LINES = 2_000
        private const val MAX_BYTES = 256 * 1024L

        /** `2026-12-01 10:15:00  NONE  headroom 0.42  battery 31.5 °C 78 % charging  level NORMAL  car=ANIMATED/30 phone=—`. */
        fun line(epochMs: Long, s: ThermalSnapshot, modes: Map<String, LiveStatus>): String {
            val r = s.reading
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(epochMs))
            val headroom = r.headroom?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
            val temp = r.batteryTempC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "— °C"
            val pct = r.batteryPercent?.let { "$it %" } ?: "— %"
            val charging = when (r.charging) {
                true -> "charging"
                false -> "on battery"
                null -> "?"
            }
            val level = s.level.name + (if (s.override != null) " (override)" else "")
            val frames = if (modes.isEmpty()) "—" else modes.entries.sortedBy { it.key }.joinToString(" ") { (k, v) ->
                "$k=" + if (v.decision.animated) "ANIMATED/${v.decision.fps}" else "ON_DEMAND"
            }
            return "$time  ${ThermalStatus.name(r.status)}  headroom $headroom  battery $temp $pct $charging  level $level  $frames"
        }
    }
}
