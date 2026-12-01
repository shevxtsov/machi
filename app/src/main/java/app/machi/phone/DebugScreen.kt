package app.machi.phone

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.machi.appGraph
import app.machi.data.car.MotionState
import app.machi.data.weather.WmoCode
import app.machi.debug.DebugLab
import app.machi.phone.SceneStateText.label
import app.machi.car.DiagnosticsText
import app.machi.render.FrameMode
import app.machi.render.RenderStats
import app.machi.render.SceneRenderer
import app.machi.render.ThermalLevel
import app.machi.scene.DayPhase
import app.machi.scene.SceneFrame
import app.machi.scene.WeatherHistory
import app.machi.settings.DebugOverrides
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Debug tab (debug builds only): the scene on top, overrides below. Overrides go to the shared
 * DataStore, so Android Auto (DHU) shows the same state. Weather overrides get their own
 * history with a debug clock; "Прогнать все состояния" shows every row of the
 * "Погода → сцена" table for 3 s.
 */
@Composable
fun DebugScreen() {
    val graph = LocalContext.current.appGraph
    var renderer by remember { mutableStateOf<SceneRenderer?>(null) }
    val city by graph.city.collectAsStateWithLifecycle()
    var frame by remember { mutableStateOf<SceneFrame?>(null) }
    val o by graph.debug.overrides.collectAsStateWithLifecycle()
    val lab by graph.debugLab.state.collectAsStateWithLifecycle()
    val stats by (renderer?.stats ?: EMPTY_STATS).collectAsStateWithLifecycle()
    val liveModes by graph.live.modes.collectAsStateWithLifecycle()
    val thermal by graph.thermal.state.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val running = lab.run != null
    val edit = graph.debug::update

    Column {
        Box(Modifier.fillMaxWidth().weight(0.45f)) {
            ScenePreview(
                simulatePanel = false,
                modifier = Modifier.fillMaxSize(),
                onRendererReady = { renderer = it },
                onFrame = { frame = it },
            )
            lab.run?.let { r ->
                Overlay(
                    "Прогон ${r.index}/${r.total} · ${r.step.row}\n${r.step.title}",
                    Modifier.align(Alignment.TopStart),
                )
            }
            if (o.showFps) FpsOverlay(stats, Modifier.align(Alignment.BottomEnd))
        }
        Column(
            Modifier.weight(0.55f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            frame?.let { f ->
                SceneStateText.lines(f, lab.overrides.active).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { if (running) graph.debugLab.stopRun() else graph.debugLab.runAll() }) {
                    Text(if (running) "Остановить прогон" else "Прогнать все состояния")
                }
                OutlinedButton(onClick = graph.debug::clear, enabled = !running) { Text("Сбросить всё") }
            }
            HorizontalDivider()

            Section("Погода, код WMO")
            Chips(
                options = listOf<Int?>(null) + WMO_CODES,
                selected = o.wmo,
                enabled = !running,
                label = { it?.let { c -> "$c ${WmoCode.describe(c).text}" } ?: "Авто" },
            ) { c -> edit { it.copy(wmo = c) } }

            TemperatureRow(o, !running, edit)
            CloudRow(o, !running, edit)
            DateRow(o, !running, edit)

            Section("Время суток")
            Chips(listOf<DayPhase?>(null) + DayPhase.entries, o.phase, !running, { it?.label ?: "Авто" }) { p ->
                edit { it.copy(phase = p) }
            }

            HistoryRow(lab, graph.debugLab, city.sceneConfig.thresholds, !running)

            stats.engine?.let { e ->
                // Filament's own counts when the city went on screen: switching back and forth must repeat them.
                Text("Движок (${stats.cityId}): $e", style = MaterialTheme.typography.bodySmall)
            }

            Section("Живой режим")
            for ((name, status) in liveModes.entries.sortedBy { it.key }) {
                Text(
                    (if (name == LIVE_NAME) "Превью: " else "Android Auto: ") + DiagnosticsText.live(status) +
                        " · движение ${status.motion.name}" +
                        (status.pauseAtMs?.let { at ->
                            val left = ((at - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0)
                            " · пауза через ${left / 60}:${"%02d".format(left % 60)}"
                        } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(DiagnosticsText.thermal(thermal), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Анимация на стоянке (настройка)", Modifier.weight(1f))
                Switch(checked = settings.animateWhenParked, onCheckedChange = graph.settings::setAnimateWhenParked)
            }
            Section("Движение (на телефоне скорости нет: «Авто» = UNKNOWN)")
            Chips(listOf<MotionState?>(null) + MotionState.entries, o.motion, !running, { it?.name ?: "Авто" }) { m ->
                edit { it.copy(motion = m) }
            }
            Section("Нагрев (вместо ThermalGovernor)")
            Chips(listOf<ThermalLevel?>(null) + ThermalLevel.entries, o.thermal, !running, { it?.name ?: "Авто" }) { t ->
                edit { it.copy(thermal = t) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("FPS и время кадра", Modifier.weight(1f))
                Switch(checked = o.showFps, onCheckedChange = { on -> edit { it.copy(showFps = on) } })
            }
        }
    }
}

@Composable
private fun TemperatureRow(o: DebugOverrides, enabled: Boolean, edit: ((DebugOverrides) -> DebugOverrides) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Температура: " + (o.tempC?.let { "%+.1f °C".format(it) } ?: "авто"), Modifier.weight(1f))
        Switch(
            checked = o.tempC != null,
            enabled = enabled,
            onCheckedChange = { on -> edit { it.copy(tempC = if (on) 0.0 else null) } },
        )
    }
    if (o.tempC != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            for (d in listOf(-5.0, -1.0, -0.5, 0.5, 1.0, 5.0)) {
                OutlinedButton(enabled = enabled, onClick = { edit { it.copy(tempC = ((it.tempC ?: 0.0) + d).coerceIn(-30.0, 40.0)) } }) {
                    Text("%+.1f".format(d).replace(".0", ""))
                }
            }
        }
        StepSlider(o.tempC.toFloat(), -20f..35f, steps = 109, enabled) { v ->
            edit { it.copy(tempC = (v * 2).roundToInt() / 2.0) }
        }
    }
}

@Composable
private fun CloudRow(o: DebugOverrides, enabled: Boolean, edit: ((DebugOverrides) -> DebugOverrides) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Облачность: " + (o.cloudCover?.let { "$it %" } ?: "авто"), Modifier.weight(1f))
        Switch(
            checked = o.cloudCover != null,
            enabled = enabled,
            onCheckedChange = { on -> edit { it.copy(cloudCover = if (on) 50 else null) } },
        )
    }
    if (o.cloudCover != null) {
        StepSlider(o.cloudCover.toFloat(), 0f..100f, steps = 19, enabled) { v ->
            edit { it.copy(cloudCover = (v / 5f).roundToInt() * 5) }
        }
    }
}

@Composable
private fun DateRow(o: DebugOverrides, enabled: Boolean, edit: ((DebugOverrides) -> DebugOverrides) -> Unit) {
    Section("Дата (сезон): " + (o.date?.format(DATE) ?: "сегодня"))
    Chips(listOf<Pair<String, LocalDate>?>(null) + DATES, DATES.firstOrNull { it.second == o.date }, enabled, {
        it?.first ?: "Сегодня"
    }) { d -> edit { it.copy(date = d?.second) } }
    if (o.date != null) {
        val year = o.date.year
        StepSlider(o.date.dayOfYear.toFloat(), 1f..o.date.lengthOfYear().toFloat(), steps = 0, enabled) { v ->
            edit { it.copy(date = LocalDate.ofYearDay(year, v.roundToInt())) }
        }
    }
}

/** Debug weather history: what the snow and wet rules remember, and the debug clock. */
@Composable
private fun HistoryRow(
    lab: DebugLab.State,
    labControl: DebugLab,
    th: app.machi.scene.SceneThresholds,
    enabled: Boolean,
) {
    Section("История погоды (отладка)")
    if (lab.weather == null) {
        Text(
            "Включается вместе с переопределением погоды; реальная история не трогается.",
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }
    val now = System.currentTimeMillis() + lab.clockOffsetMs
    val m = lab.memory
    fun ago(at: Long?) = at?.let { "${((now - it) / 60_000L).coerceAtLeast(0)} мин назад" } ?: "не было"
    Text(
        "Часы: +${lab.clockOffsetMs / 3_600_000L} ч ${lab.clockOffsetMs / 60_000L % 60} мин  ·  " +
            "снег: ${WeatherHistory.snow(m, now, th).label}\n" +
            "холод или снегопад: ${ago(m.snowKeptAtMs)}  ·  дождь: ${ago(m.wetAtMs)}",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        OutlinedButton(enabled = enabled, onClick = { labControl.advanceClock(15 * 60_000L) }) { Text("+15 мин") }
        OutlinedButton(enabled = enabled, onClick = { labControl.advanceClock(60 * 60_000L) }) { Text("+1 ч") }
        OutlinedButton(enabled = enabled, onClick = { labControl.advanceClock(3 * 60 * 60_000L) }) { Text("+3 ч") }
        OutlinedButton(enabled = enabled, onClick = labControl::resetHistory) { Text("Сбросить историю") }
    }
}

/** A slider that writes only when the finger is lifted: one DataStore write, one frame. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StepSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    onDone: (Float) -> Unit,
) {
    val done by rememberUpdatedState(onDone)
    val state = remember(value, range, steps) { SliderState(value, steps, range) }
    Slider(
        state = state,
        onValueChange = { state.value = it },
        enabled = enabled,
        onValueChangeFinished = { done(state.value) },
    )
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun <T> Chips(
    options: List<T>,
    selected: T,
    enabled: Boolean,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { v ->
            FilterChip(selected = v == selected, enabled = enabled, onClick = { onSelect(v) }, label = { Text(label(v)) })
        }
    }
}

@Composable
private fun Overlay(text: String, modifier: Modifier) {
    Text(
        text,
        modifier = modifier.padding(6.dp).background(Color(0xB0101418)).padding(horizontal = 8.dp, vertical = 4.dp),
        color = Color.White,
        style = MaterialTheme.typography.labelMedium,
    )
}

/**
 * Frames per second and CPU time per frame. Animated: the renderer's own once-a-second count
 * (rate, average and worst CPU time); static: frames in the last second (idle shows 0 fps).
 */
@Composable
private fun FpsOverlay(stats: RenderStats, modifier: Modifier) {
    var fps by remember { mutableIntStateOf(0) }
    val frames by rememberUpdatedState(stats.framesDrawn)
    LaunchedEffect(Unit) {
        var last = frames
        while (true) {
            delay(1_000L)
            fps = (frames - last).toInt()
            last = frames
        }
    }
    val text = if (stats.mode == FrameMode.ANIMATED) {
        "ANIMATED ${"%.1f".format(stats.fps)} fps (цель ${stats.targetFps})\n" +
            "CPU ${"%.1f".format(stats.cpuAvgMs)} / макс ${"%.1f".format(stats.cpuMaxMs)} мс · всего ${stats.framesDrawn}"
    } else {
        "ON_DEMAND $fps fps · кадр ${"%.1f".format(stats.lastFrameCpuMs)} мс · всего ${stats.framesDrawn}"
    }
    Overlay(text, modifier.width(280.dp))
}

private val WMO_CODES = listOf(0, 2, 3, 45, 53, 57, 63, 67, 73, 86, 95)

private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru"))

private val DATES = listOf(
    "Зима" to LocalDate.of(2026, 1, 20),
    "Сакура" to LocalDate.of(2026, 4, 2),
    "Весна" to LocalDate.of(2026, 5, 10),
    "Лето" to LocalDate.of(2026, 7, 15),
    "Сентябрь" to LocalDate.of(2026, 9, 5),
    "Октябрь" to LocalDate.of(2026, 10, 15),
    "Ноябрь" to LocalDate.of(2026, 11, 28),
)
