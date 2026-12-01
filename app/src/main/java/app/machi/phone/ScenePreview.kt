package app.machi.phone

import android.view.Surface
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.machi.appGraph
import app.machi.data.car.MotionState
import app.machi.debug.CameraMoves
import app.machi.render.LiveMode
import app.machi.render.PixelRect
import app.machi.render.SceneRenderer
import app.machi.render.followCity
import app.machi.scene.SceneFrame
import app.machi.scene.weatherKey
import com.google.android.filament.android.UiHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

/** Fraction of the phone preview covered by the simulated card panel (left side in landscape, bottom in portrait). */
private const val PANEL_FRACTION = 0.4f

/**
 * What the preview imitates: the phone's own surface, or an Android Auto screen — its shape and
 * where the card panel sits (the stable area is the rest). The panel sizes are what M1 measured
 * or estimated; the car reports its own through `onStableAreaChanged`.
 */
enum class PreviewSurface(val label: String, val width: Int, val height: Int, val panelLeft: Float, val panelTop: Float) {
    PHONE("Телефон", 0, 0, PANEL_FRACTION, 0f),
    CAR_800("800×480", 800, 480, 330f / 800f, 40f / 480f),
    CAR_1280("1280×720", 1280, 720, 480f / 1280f, 0f),
    CAR_1920("1920×1080", 1920, 1080, 720f / 1920f, 0f),
    CAR_WIDE("1920×720", 1920, 720, 700f / 1920f, 0f),
    ;

    val aspect: Float? get() = if (width > 0) width.toFloat() / height else null
}

/** Name of the phone preview's live mode in [app.machi.render.LiveRegistry]. */
const val LIVE_NAME = "phone"

/** The phone knows no speed: UNKNOWN, which the policy treats as driving. */
private val PHONE_MOTION = MutableStateFlow(MotionState.UNKNOWN)

/**
 * Phone preview: the same SceneRenderer as in the car, drawing into a SurfaceView, following the
 * same chosen city ([followCity]: a city picked in the settings replaces the scene here too, no
 * restart) and the same scene flow (weather and its history, time of day, debug overrides).
 * [onFrame] gets every frame put on screen, for the text under the preview.
 * With [simulatePanel] a translucent box stands in for the Android Auto card panel and the
 * stable area passed to the renderer excludes it — the city's view is framed into the rest.
 * [surface] gives the preview the shape (and the panel) of a car screen.
 *
 * Live mode: the phone has no speed of its own, so its motion is UNKNOWN (= driving) and the
 * preview stays static — unless the debug tab overrides the motion (debug builds only).
 */
@Composable
fun ScenePreview(
    simulatePanel: Boolean,
    modifier: Modifier = Modifier,
    surface: PreviewSurface = PreviewSurface.PHONE,
    /** Debug camera gestures (debug builds): look, walk, zoom; see [CameraMoves]. */
    cameraGestures: Boolean = false,
    onRendererReady: (SceneRenderer) -> Unit = {},
    onFrame: (SceneFrame) -> Unit = {},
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

    val city by graph.city.collectAsStateWithLifecycle()
    val latestOnFrame by rememberUpdatedState(onFrame)
    LaunchedEffect(renderer, lifecycleOwner) {
        // Phone preview has no host theme: dark mode off, as in DHU's day mode. The debug camera
        // exists in debug builds only (in release there never is one).
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            renderer.followCity(
                city = graph.sceneCity,
                frames = { graph.scene(it, flowOf(false)) },
                cameraOverride = { graph.debugCamera.pose(it.id) },
            ) { _, frame ->
                live.setWeather(frame.state.weatherKey)
                latestOnFrame(frame)
            }
        }
    }

    val landscape = size.width > size.height
    // The phone's portrait preview has the panel at the bottom; car screens have it on the left.
    val panelAtBottom = surface == PreviewSurface.PHONE && !landscape
    LaunchedEffect(size, simulatePanel, surface) {
        if (size.width == 0 || size.height == 0) return@LaunchedEffect
        renderer.setStableArea(
            when {
                !simulatePanel -> null
                panelAtBottom -> PixelRect(0, 0, size.width, (size.height * (1 - PANEL_FRACTION)).toInt())
                else -> PixelRect(
                    (size.width * surface.panelLeft).toInt(), (size.height * surface.panelTop).toInt(),
                    size.width, size.height,
                )
            },
        )
    }

    val gestures = if (!cameraGestures) Modifier else Modifier.pointerInput(renderer, city) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val event = awaitPointerEvent()
                val fingers = event.changes.count { it.pressed }
                val pan = event.calculatePan()
                val zoom = event.calculateZoom()
                val height = this.size.height
                // The latest pose (not the renderer's, which follows a moment later).
                val now = graph.debugCamera.poses.value[city.id] ?: city.camera
                val next = when {
                    fingers >= 2 -> CameraMoves.zoom(CameraMoves.walk(now, pan.x, pan.y, height), zoom)
                    fingers == 1 -> CameraMoves.look(now, pan.x, pan.y, height)
                    else -> now
                }
                if (next != now) graph.debugCamera.set(city.id, next)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }

    val shape = surface.aspect?.let { Modifier.aspectRatio(it) } ?: Modifier.fillMaxSize()
    Box(modifier, contentAlignment = Alignment.Center) {
        PreviewSurfaceBox(shape.onSizeChanged { size = it }.then(gestures), renderer, simulatePanel, panelAtBottom, surface)
    }
}

@Composable
private fun PreviewSurfaceBox(
    modifier: Modifier,
    renderer: SceneRenderer,
    simulatePanel: Boolean,
    panelAtBottom: Boolean,
    surface: PreviewSurface,
) {
    Box(modifier) {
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
            val panel = if (panelAtBottom) {
                Modifier.fillMaxWidth().fillMaxHeight(PANEL_FRACTION).align(Alignment.BottomCenter)
            } else {
                Modifier.fillMaxHeight().fillMaxWidth(surface.panelLeft).align(Alignment.CenterStart)
            }
            Box(
                panel
                    .background(Color(0x99202330))
                    .border(1.dp, Color(0xCCFFFFFF)),
            )
        }
    }
}
