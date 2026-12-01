package app.machi.phone

import android.view.Surface
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.machi.appGraph
import app.machi.city.City
import app.machi.data.car.MotionState
import app.machi.render.LiveMode
import app.machi.render.PixelRect
import app.machi.render.SceneRenderer
import app.machi.scene.SceneFrame
import app.machi.scene.weatherKey
import com.google.android.filament.android.UiHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow

/** Fraction of the preview covered by the simulated card panel (left side in landscape, bottom in portrait). */
private const val PANEL_FRACTION = 0.4f

/** Name of the phone preview's live mode in [app.machi.render.LiveRegistry]. */
const val LIVE_NAME = "phone"

/** The phone knows no speed: UNKNOWN, which the policy treats as driving. */
private val PHONE_MOTION = MutableStateFlow(MotionState.UNKNOWN)

/**
 * Phone preview: the same SceneRenderer as in the car, drawing into a SurfaceView, with the
 * same city and the same scene flow (weather and its history, time of day, debug overrides).
 * With [simulatePanel] a translucent box stands in for the Android Auto card panel and the
 * stable area passed to the renderer excludes it — the block must stay fully visible.
 *
 * Live mode: the phone has no speed of its own, so its motion is UNKNOWN (= driving) and the
 * preview stays static — unless the debug tab overrides the motion (debug builds only).
 */
@Composable
fun ScenePreview(
    city: City,
    frame: SceneFrame?,
    simulatePanel: Boolean,
    modifier: Modifier = Modifier,
    onRendererReady: (SceneRenderer) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current
    val renderer = remember { SceneRenderer(context) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val graph = context.appGraph
    val liveScope = remember(renderer) { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    val live = remember(renderer) {
        LiveMode(
            name = LIVE_NAME,
            scope = liveScope,
            motion = PHONE_MOTION,
            settings = graph.settings.settings,
            thermal = graph.thermal,
            overrides = graph.debug.overrides,
            registry = graph.live,
            apply = renderer::setLive,
        )
    }

    DisposableEffect(renderer, lifecycleOwner) {
        onRendererReady(renderer)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    renderer.resume()
                    live.setVisible(true)
                }
                Lifecycle.Event.ON_STOP -> {
                    live.setVisible(false)
                    renderer.pause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            live.close()
            liveScope.cancel()
            renderer.destroy()
        }
    }

    LaunchedEffect(renderer, city) { renderer.loadCity(city) }
    LaunchedEffect(renderer, frame) {
        frame?.let {
            renderer.setFrame(it)
            live.setWeather(it.state.weatherKey)
        }
    }

    val landscape = size.width > size.height
    LaunchedEffect(size, simulatePanel) {
        if (size.width == 0 || size.height == 0) return@LaunchedEffect
        renderer.setStableArea(
            when {
                !simulatePanel -> null
                landscape -> PixelRect((size.width * PANEL_FRACTION).toInt(), 0, size.width, size.height)
                else -> PixelRect(0, 0, size.width, (size.height * (1 - PANEL_FRACTION)).toInt())
            },
        )
    }

    Box(modifier.onSizeChanged { size = it }) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                SurfaceView(ctx).also { surfaceView ->
                    val helper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
                    helper.renderCallback = object : UiHelper.RendererCallback {
                        override fun onNativeWindowChanged(surface: Surface) = renderer.attach(surface)
                        override fun onDetachedFromSurface() = renderer.detach()
                        override fun onResized(width: Int, height: Int) = renderer.resize(width, height)
                    }
                    helper.attachTo(surfaceView)
                    surfaceView.tag = helper
                }
            },
            onRelease = { (it.tag as? UiHelper)?.detach() },
        )
        if (simulatePanel) {
            val panel = if (landscape) {
                Modifier.fillMaxHeight().fillMaxWidth(PANEL_FRACTION).align(Alignment.CenterStart)
            } else {
                Modifier.fillMaxWidth().fillMaxHeight(PANEL_FRACTION).align(Alignment.BottomCenter)
            }
            Box(
                panel
                    .background(Color(0x99202330))
                    .border(1.dp, Color(0xCCFFFFFF)),
            )
        }
    }
}
