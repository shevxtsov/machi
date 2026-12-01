package app.machi.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.machi.appGraph
import app.machi.car.CardFormatter
import app.machi.car.DiagnosticsText
import app.machi.data.weather.LocationSource
import app.machi.data.weather.WmoCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the car reported last time, the live mode and heat (with the heat log in debug builds),
 * the weather pipeline and the last 10 weather requests.
 */
@Composable
fun DiagnosticsScreen() {
    val graph = LocalContext.current.appGraph
    val car by graph.diagnostics.lastCarDiagnostics.collectAsState(initial = null)
    val liveModes by graph.live.modes.collectAsState()
    val thermal by graph.thermal.state.collectAsState()
    val heatLog = graph.thermal.log
    val logVersion by (heatLog?.version ?: NO_LOG).collectAsState()
    var logLines by remember { mutableStateOf(emptyList<String>()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(heatLog, logVersion) { logLines = heatLog?.tail(LOG_LINES).orEmpty() }
    val weather by graph.weather.state.collectAsState()
    val status by graph.weather.status.collectAsState()
    val log by graph.weather.log.collectAsState()
    val fmt = remember { SimpleDateFormat("dd.MM HH:mm:ss", Locale.US) }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

    Column(
        Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Данные машины (последняя сессия)", style = MaterialTheme.typography.titleMedium)
        val record = car
        if (record == null) {
            Text("Ещё не было ни одной сессии Android Auto.")
        } else {
            Text("${fmt.format(Date(record.recordedAtEpochMs))} · Car API ${record.carApiLevel}")
            record.fields.forEach { f ->
                Text("${f.name}: ${f.status}${f.value?.let { " = $it" } ?: ""}", style = mono)
            }
        }
        HorizontalDivider()

        Text("Живой режим и нагрев", style = MaterialTheme.typography.titleMedium)
        if (liveModes.isEmpty()) Text("Сцена сейчас нигде не показывается.")
        for ((name, status) in liveModes.entries.sortedBy { it.key }) {
            Text(
                (if (name == LIVE_NAME) "Превью на телефоне: " else "Android Auto: ") + DiagnosticsText.live(status) +
                    " · движение ${status.motion.name}",
            )
        }
        Text(DiagnosticsText.thermal(thermal))
        Text(
            "Сейчас по датчикам — ${thermal.raw.name}; понижение уровня — после 2 минут спокойного статуса.",
            style = MaterialTheme.typography.bodySmall,
        )
        HorizontalDivider()

        Text("Лог нагрева", style = MaterialTheme.typography.titleMedium)
        if (heatLog == null) {
            Text("Пишется только в debug-сборке.")
        } else {
            Text(
                "Раз в минуту, пока сцена видна: статус, запас (headroom), батарея, уровень, режим кадров. " +
                    "Файл: ${heatLog.file.absolutePath}",
                style = MaterialTheme.typography.bodySmall,
            )
            if (logLines.isEmpty()) Text("Пока пусто.")
            logLines.asReversed().forEach { Text(it, style = mono) }
            OutlinedButton(onClick = { scope.launch { heatLog.clear() } }) { Text("Очистить лог") }
        }
        HorizontalDivider()

        Text("Погода", style = MaterialTheme.typography.titleMedium)
        val source = when (status.location?.source) {
            LocationSource.DEVICE -> "по геолокации"
            LocationSource.SCENE_CITY -> "город сцены"
            LocationSource.SCENE_CITY_FALLBACK -> "город сцены (геолокация недоступна)"
            null -> "точка ещё не определена"
        }
        Text("Точка: $source")
        weather?.let { w ->
            val now = System.currentTimeMillis()
            Text(
                "${CardFormatter.temperature(w.tempC)} (ощущается ${CardFormatter.temperature(w.apparentC)}), " +
                    "${WmoCode.describe(w.wmo).text}, облачность ${w.cloudCover}%, ветер ${w.windKmh} км/ч",
            )
            Text("Получено ${fmt.format(Date(w.fetchedAtEpochMs))} (${CardFormatter.age(w.ageMs(now))} назад), ${w.timezone}")
            Text(
                "Восход ${w.sunriseEpochMs?.let { fmt.format(Date(it)) } ?: "—"}, " +
                    "закат ${w.sunsetEpochMs?.let { fmt.format(Date(it)) } ?: "—"}",
            )
        } ?: Text("Кэша нет.")
        status.lastError?.let { Text("Последняя ошибка: $it") }
        OutlinedButton(onClick = graph.weather::refresh, enabled = !status.inFlight) {
            Text(if (status.inFlight) "Запрос идёт…" else "Обновить погоду")
        }
        HorizontalDivider()

        Text("Последние запросы", style = MaterialTheme.typography.titleMedium)
        if (log.isEmpty()) Text("Запросов не было.")
        log.forEach { r ->
            Text(
                "${fmt.format(Date(r.startedAtEpochMs))}  ${if (r.ok) "ok " else "ERR"}  " +
                    "${r.durationMs} мс  ${"%.2f".format(Locale.US, r.coordinates.lat)}," +
                    "${"%.2f".format(Locale.US, r.coordinates.lon)}" +
                    (if (r.attempt > 0) "  повтор ${r.attempt}" else "") +
                    (r.error?.let { "  $it" } ?: ""),
                style = mono,
            )
        }
    }
}

/** The newest heat log lines shown (newest first). */
private const val LOG_LINES = 60

private val NO_LOG: StateFlow<Int> = MutableStateFlow(0)
