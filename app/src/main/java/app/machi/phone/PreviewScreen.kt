package app.machi.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.machi.R
import app.machi.render.RenderStats
import app.machi.render.SceneAssets
import app.machi.render.SceneRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Composable
fun PreviewScreen() {
    var simulatePanel by remember { mutableStateOf(true) }
    var renderer by remember { mutableStateOf<SceneRenderer?>(null) }
    val stats by (renderer?.stats ?: EMPTY_STATS).collectAsState()

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding()) {
            Text(
                stringResource(R.string.preview_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(16.dp),
            )
            ScenePreview(
                sceneAsset = SceneAssets.TEST_CUBE,
                simulatePanel = simulatePanel,
                modifier = Modifier.fillMaxWidth().weight(1f),
                onRendererReady = { renderer = it },
            )
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = simulatePanel, onCheckedChange = { simulatePanel = it })
                    Text(stringResource(R.string.preview_simulate_panel), Modifier.padding(start = 12.dp))
                }
                Text(
                    stringResource(R.string.preview_frames, stats.framesDrawn) +
                        "  ·  ${stats.viewportWidth}×${stats.viewportHeight}" +
                        (stats.firstSceneFrameMs?.let { "  ·  первый кадр ${it} мс" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private val EMPTY_STATS: StateFlow<RenderStats> = MutableStateFlow(RenderStats())
