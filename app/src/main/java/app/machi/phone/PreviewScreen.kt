package app.machi.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import app.machi.R
import app.machi.appGraph
import app.machi.car.CardFormatter
import app.machi.render.RenderStats
import app.machi.render.SceneRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** The scene with the current weather, and its SceneState as text. Debug overrides live on their own tab. */
@Composable
fun PreviewScreen() {
    val graph = LocalContext.current.appGraph
    var simulatePanel by remember { mutableStateOf(true) }
    var renderer by remember { mutableStateOf<SceneRenderer?>(null) }
    val city by graph.city.collectAsStateWithLifecycle()
    // Phone preview has no host theme: dark mode off, as in DHU's day mode.
    val sceneFlow = remember(city) { graph.scene(city, flowOf(false)) }
    val frame by sceneFlow.collectAsStateWithLifecycle(initialValue = null)
    val lab by graph.debugLab.state.collectAsStateWithLifecycle()
    val stats by (renderer?.stats ?: EMPTY_STATS).collectAsStateWithLifecycle()
    val weather by graph.weather.state.collectAsStateWithLifecycle()
    val weatherStatus by graph.weather.status.collectAsStateWithLifecycle()

    Column {
        ScenePreview(
            city = city,
            frame = frame,
            simulatePanel = simulatePanel,
            modifier = Modifier.fillMaxWidth().weight(1f),
            onRendererReady = { renderer = it },
        )
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(city.sceneTitle, style = MaterialTheme.typography.titleMedium)
            Text(
                "Погода: " + CardFormatter.weather(weather, System.currentTimeMillis()) +
                    (weather?.let { "  ·  обновлено ${CardFormatter.age(it.ageMs(System.currentTimeMillis()))} назад" } ?: "") +
                    (weatherStatus.lastError?.let { "  ·  ошибка: $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (lab.overrides.active) {
                Text(
                    "Действуют переопределения отладки (вкладка «Отладка»)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            frame?.let { f ->
                SceneStateText.lines(f, lab.overrides.active).forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            } ?: Text("Сцена: —", style = MaterialTheme.typography.bodySmall)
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

internal val EMPTY_STATS: StateFlow<RenderStats> = MutableStateFlow(RenderStats())
