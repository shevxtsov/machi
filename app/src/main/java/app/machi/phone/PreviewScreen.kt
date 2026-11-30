package app.machi.phone

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.machi.BuildConfig
import app.machi.R
import app.machi.appGraph
import app.machi.car.CardFormatter
import app.machi.render.RenderStats
import app.machi.render.SceneRenderer
import app.machi.scene.DayPhase
import app.machi.scene.Lighting
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlin.math.roundToInt

@Composable
fun PreviewScreen() {
    val graph = LocalContext.current.appGraph
    var simulatePanel by remember { mutableStateOf(true) }
    var renderer by remember { mutableStateOf<SceneRenderer?>(null) }
    val city by graph.city.collectAsStateWithLifecycle()
    // Phone preview has no host theme: dark mode off, as in DHU's day mode.
    val lightingFlow = remember(city) { graph.lighting(city, flowOf(false)) }
    val lighting by lightingFlow.collectAsStateWithLifecycle(initialValue = null)
    val overrides by graph.debug.overrides.collectAsStateWithLifecycle()
    val stats by (renderer?.stats ?: EMPTY_STATS).collectAsStateWithLifecycle()
    val weather by graph.weather.state.collectAsStateWithLifecycle()
    val weatherStatus by graph.weather.status.collectAsStateWithLifecycle()

    Column {
        ScenePreview(
            city = city,
            lighting = lighting,
            simulatePanel = simulatePanel,
            modifier = Modifier.fillMaxWidth().weight(1f),
            onRendererReady = { renderer = it },
        )
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(city.sceneTitle, style = MaterialTheme.typography.titleMedium)
            Text(
                "Погода: " + CardFormatter.weather(weather, System.currentTimeMillis()) +
                    (weather?.let { "  ·  обновлено ${CardFormatter.age(it.ageMs(System.currentTimeMillis()))} назад" } ?: "") +
                    (weatherStatus.lastError?.let { "  ·  ошибка: $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                lighting?.let { phaseText(it, overrides.phase != null) } ?: "Фаза: —",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (BuildConfig.DEBUG) {
                PhasePicker(selected = overrides.phase, onSelect = graph.debug::setPhase)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = simulatePanel, onCheckedChange = { simulatePanel = it })
                Text(stringResource(R.string.preview_simulate_panel), Modifier.padding(start = 12.dp))
            }
            Text(
                stringResource(R.string.preview_frames, stats.framesDrawn) +
                    "  ·  ${stats.viewportWidth}×${stats.viewportHeight}" +
                    (stats.firstSceneFrameMs?.let { "  ·  первый кадр $it мс" } ?: if (stats.loading) "  ·  загрузка…" else ""),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
            )
        }
    }
}

/** Debug only: fixes the time-of-day phase in the preview and in Android Auto (shared DataStore). */
@Composable
private fun PhasePicker(selected: DayPhase?, onSelect: (DayPhase?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text("Авто") })
        DayPhase.entries.forEach { phase ->
            FilterChip(selected = selected == phase, onClick = { onSelect(phase) }, label = { Text(phase.label) })
        }
    }
}

val DayPhase.label: String
    get() = when (this) {
        DayPhase.NIGHT -> "Ночь"
        DayPhase.DAWN -> "Рассвет"
        DayPhase.DAY -> "День"
        DayPhase.GOLDEN -> "Золотой час"
        DayPhase.DUSK -> "Сумерки"
    }

private fun phaseText(l: Lighting, overridden: Boolean): String {
    val b = l.blend
    val mix = if (b.inTransition) "  ·  ${b.from.label} → ${b.to.label} ${(b.t * 100).roundToInt()} %" else ""
    val source = if (overridden) "  ·  отладка" else ""
    return "Фаза: ${b.phase.label}$mix$source  ·  EV ${"%.1f".format(l.ev100)}"
}

private val EMPTY_STATS: StateFlow<RenderStats> = MutableStateFlow(RenderStats())
