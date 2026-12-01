package app.machi.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import app.machi.debug.CameraMoves
import app.machi.render.CameraSetup
import app.machi.render.RenderStats
import app.machi.render.SceneRenderer
import app.machi.scene.SceneFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * The scene with the current weather, and its SceneState as text. Debug overrides live on their
 * own tab. The preview can take the shape of a car screen (with its card panel). With more than one
 * city, chips switch the city in place (the setting shared with Android Auto). In debug builds the
 * camera follows gestures and its pose (per city) can be copied into city.json.
 */
@Composable
fun PreviewScreen() {
    val context = LocalContext.current
    val graph = context.appGraph
    var simulatePanel by remember { mutableStateOf(true) }
    var surface by rememberSaveable { mutableStateOf(PreviewSurface.PHONE) }
    var renderer by remember { mutableStateOf<SceneRenderer?>(null) }
    val city by graph.city.collectAsStateWithLifecycle()
    // The frame on screen (for the text below), from the preview: always of the city it shows.
    var frame by remember { mutableStateOf<SceneFrame?>(null) }
    val lab by graph.debugLab.state.collectAsStateWithLifecycle()
    val stats by (renderer?.stats ?: EMPTY_STATS).collectAsStateWithLifecycle()
    val weather by graph.weather.state.collectAsStateWithLifecycle()
    val weatherStatus by graph.weather.status.collectAsStateWithLifecycle()
    val debugPoses by graph.debugCamera.poses.collectAsStateWithLifecycle()
    val debugCamera = debugPoses[city.id]

    Column {
        ScenePreview(
            simulatePanel = simulatePanel,
            modifier = Modifier.fillMaxWidth().weight(1f),
            surface = surface,
            cameraGestures = BuildConfig.DEBUG,
            onRendererReady = { renderer = it },
            onFrame = { frame = it },
        )
        Column(
            Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(city.sceneTitle, style = MaterialTheme.typography.titleMedium)
            if (graph.cities.cities.size > 1) {
                // The same choice as in the settings (shared with Android Auto): the preview switches
                // city in place, the way the car does.
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    graph.cities.cities.forEach { c ->
                        FilterChip(selected = c.id == city.id, onClick = { graph.settings.setCity(c.id) }, label = { Text(c.name) })
                    }
                }
            }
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
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PreviewSurface.entries.forEach { s ->
                    FilterChip(selected = s == surface, onClick = { surface = s }, label = { Text(s.label) })
                }
            }
            if (BuildConfig.DEBUG) {
                DebugCameraControls(
                    camera = debugCamera ?: city.camera,
                    tuned = debugCamera != null,
                    onRaise = { steps -> graph.debugCamera.set(city.id, CameraMoves.raise(debugCamera ?: city.camera, steps)) },
                    onReset = { graph.debugCamera.reset(city.id) },
                    onCopy = { copyToClipboard(context, (debugCamera ?: city.camera).toCityJson()) },
                )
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

/**
 * The debug camera (debug builds): its pose in city.json terms, height buttons, reset, and a copy
 * of the `camera` object for city.json. The gestures themselves are on the preview.
 */
@Composable
private fun DebugCameraControls(
    camera: CameraSetup,
    tuned: Boolean,
    onRaise: (Int) -> Unit,
    onReset: () -> Unit,
    onCopy: () -> Unit,
) {
    Text(
        (if (tuned) "Камера (отладка, жесты): " else "Камера из city.json: ") +
            String.format(
                Locale.US,
                "x %.1f · z %.1f · высота %.1f м · поворот %.1f° · наклон %.1f° · угол %.1f°",
                camera.x, camera.z, camera.heightM, camera.yawDeg, camera.pitchDeg, camera.fovDeg,
            ),
        style = MaterialTheme.typography.bodySmall,
        color = if (tuned) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
    Text(
        "Один палец — осмотреться, два — идти, щипок — приблизить",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { onRaise(-1) }) { Text("Ниже") }
        OutlinedButton(onClick = { onRaise(1) }) { Text("Выше") }
        OutlinedButton(onClick = onReset, enabled = tuned) { Text("Сбросить камеру") }
        Button(onClick = onCopy) { Text("Скопировать в city.json") }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("city.json camera", text))
    // Android 13+ confirms a copy itself.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, "Скопировано: $text", Toast.LENGTH_LONG).show()
    }
}

internal val EMPTY_STATS: StateFlow<RenderStats> = MutableStateFlow(RenderStats())
