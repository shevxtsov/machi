package app.machi.render

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Counters for the debug UI and for checking that the GPU idles between events. */
data class RenderStats(
    val framesDrawn: Long = 0,
    val lastFrameUptimeMs: Long = 0,
    /** Time from [SceneRenderer.loadScene] to the first frame with the scene fully loaded. */
    val firstSceneFrameMs: Long? = null,
    val loading: Boolean = false,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
)

/**
 * Light preset for one time-of-day phase. In M1 there is a single built-in day preset;
 * from M3 presets come from city.json.
 */
data class LightPreset(
    val sunAzimuthDeg: Double = 135.0,
    val sunElevationDeg: Double = 50.0,
    val sunColorHex: String = "#FFF4E5",
    val sunLux: Float = 100_000f,
    val backgroundHex: String = "#CFE3F2",
    val ev100: Double = 15.0,
    val iblIntensity: Float = 30_000f,
)

/**
 * Filament renderer for one surface (Android Auto surface or the phone preview SurfaceView).
 *
 * All methods must be called on the main thread: the car host delivers SurfaceCallback there,
 * and Choreographer frames arrive there too. File IO happens on Dispatchers.IO.
 */
class SceneRenderer(
    context: Context,
    private val cameraSetup: CameraSetup = CameraSetup(),
    private val preset: LightPreset = LightPreset(),
    clock: FrameClock = ChoreographerFrameClock(),
) {
    private val assets = context.assets

    init {
        FilamentRuntime.init()
    }

    private val engine: Engine = Engine.Builder().backend(Engine.Backend.OPENGL).build()
    private val renderer = engine.createRenderer()
    private val scene = engine.createScene()
    private val view = engine.createView()
    private val entityManager = EntityManager.get()
    private val cameraEntity = entityManager.create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val sunEntity = entityManager.create()
    private val materialProvider = UbershaderProvider(engine)
    private val assetLoader = AssetLoader(engine, materialProvider, entityManager)
    private val resourceLoader = ResourceLoader(engine, true)
    private val colorGrading: ColorGrading = ColorGrading.Builder()
        .toneMapper(ToneMapper.Agx())
        .build(engine)
    private val indirectLight: IndirectLight
    private val skybox: Skybox

    private val scope = MainScope()
    private val scheduler = FrameScheduler(clock, ::drawFrame)

    private var swapChain: SwapChain? = null
    private var asset: FilamentAsset? = null
    private var loading = false
    private var loadStartedAt = 0L
    private var bounds: SceneBounds? = null
    private var fitPoints: List<Vec3> = emptyList()
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var stableArea: PixelRect? = null
    private var darkMode = false
    private var destroyed = false

    /**
     * Extra frames after a surface is created or resized. Some compositors drop the first
     * buffer of a new surface; with on-demand rendering that would leave the screen black
     * until the next event, so a new surface gets a short burst instead of a single frame.
     */
    private var settleFrames = 0

    private val _stats = MutableStateFlow(RenderStats())
    val stats: StateFlow<RenderStats> = _stats.asStateFlow()

    /** Last visible area reported by the host; kept for diagnostics. */
    var visibleArea: PixelRect? = null
        private set

    init {
        view.setScene(scene)
        view.setCamera(camera)
        view.setColorGrading(colorGrading)
        view.setAntiAliasing(View.AntiAliasing.NONE)
        view.setMultiSampleAntiAliasingOptions(
            View.MultiSampleAntiAliasingOptions().apply { enabled = true; sampleCount = 4 },
        )
        view.setShadowType(View.ShadowType.PCF)
        view.setAmbientOcclusionOptions(View.AmbientOcclusionOptions().apply { enabled = false })
        view.setScreenSpaceReflectionsOptions(View.ScreenSpaceReflectionsOptions().apply { enabled = false })
        view.setDynamicResolutionOptions(View.DynamicResolutionOptions().apply { enabled = false })

        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(Colors.hexToLinear(preset.sunColorHex))
            .intensity(preset.sunLux)
            .direction(sunDirection(preset.sunAzimuthDeg, preset.sunElevationDeg))
            .castShadows(true)
            .shadowOptions(LightManager.ShadowOptions().apply { mapSize = 1024; shadowCascades = 1 })
            .build(engine, sunEntity)
        scene.addEntity(sunEntity)

        // Until the KTX IBL sets arrive (M3), a flat ambient term keeps shadowed faces readable.
        indirectLight = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(0.78f, 0.82f, 0.9f))
            .intensity(preset.iblIntensity)
            .build(engine)
        scene.setIndirectLight(indirectLight)

        val bg = Colors.hexToLinear(preset.backgroundHex)
        skybox = Skybox.Builder().color(bg[0], bg[1], bg[2], 1f).build(engine)
        scene.setSkybox(skybox)

        applyExposure()
    }

    // ---- Surface lifecycle --------------------------------------------------------------

    fun attach(surface: Surface) {
        if (destroyed) return
        destroySwapChain()
        swapChain = engine.createSwapChain(surface)
        Log.d(TAG, "attach $surface")
        settleFrames = SURFACE_SETTLE_FRAMES
        requestFrame()
    }

    fun resize(width: Int, height: Int) {
        if (destroyed || width <= 0 || height <= 0) return
        viewportWidth = width
        viewportHeight = height
        Log.d(TAG, "resize ${width}x$height")
        view.setViewport(Viewport(0, 0, width, height))
        updateCamera()
        settleFrames = SURFACE_SETTLE_FRAMES
        requestFrame()
    }

    /** Surface is going away: free the SwapChain but keep the engine and assets. */
    fun detach() {
        if (destroyed) return
        Log.d(TAG, "detach")
        destroySwapChain()
    }

    /** Area not covered by the card panel; the block is fitted and centred into it. */
    fun setStableArea(area: PixelRect?) {
        if (destroyed || area == stableArea) return
        stableArea = area
        updateCamera()
        requestFrame()
    }

    fun setVisibleArea(area: PixelRect?) {
        visibleArea = area
    }

    /** Host dark theme by day: −1 EV so the screen does not dazzle. */
    fun setDarkMode(enabled: Boolean) {
        if (destroyed || enabled == darkMode) return
        darkMode = enabled
        applyExposure()
        requestFrame()
    }

    fun pause() = scheduler.pause()

    fun resume() = scheduler.resume()

    fun requestFrame() {
        if (!destroyed) scheduler.requestFrame()
    }

    // ---- Scene loading --------------------------------------------------------------------

    /** Reads the .glb on IO, creates the asset on the main thread, streams textures over frames. */
    fun loadScene(assetPath: String) {
        if (destroyed) return
        loadStartedAt = SystemClock.uptimeMillis()
        _stats.value = _stats.value.copy(firstSceneFrameMs = null, loading = true)
        scope.launch {
            val bytes = try {
                withContext(Dispatchers.IO) { assets.open(assetPath).use { it.readBytes() } }
            } catch (e: Exception) {
                Log.e(TAG, "Cannot read $assetPath", e)
                return@launch
            }
            if (destroyed) return@launch
            val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            buffer.put(bytes)
            buffer.flip()
            replaceAsset(buffer, assetPath)
        }
    }

    private fun replaceAsset(buffer: ByteBuffer, name: String) {
        clearAsset()
        val newAsset = assetLoader.createAsset(buffer)
        if (newAsset == null) {
            Log.e(TAG, "gltfio could not parse $name")
            return
        }
        resourceLoader.asyncBeginLoad(newAsset)
        newAsset.releaseSourceData()
        scene.addEntities(newAsset.entities)
        asset = newAsset
        loading = true
        val box = newAsset.boundingBox
        bounds = SceneBounds(
            Vec3(box.center[0].toDouble(), box.center[1].toDouble(), box.center[2].toDouble()),
            Vec3(box.halfExtent[0].toDouble(), box.halfExtent[1].toDouble(), box.halfExtent[2].toDouble()),
        )
        fitPoints = meshBoxCorners(newAsset)
        Log.i(TAG, "Loaded $name: ${newAsset.entities.size} entities, bounds=$bounds")
        updateCamera()
        requestFrame()
    }

    private fun clearAsset() {
        val old = asset ?: return
        resourceLoader.asyncCancelLoad()
        resourceLoader.evictResourceData()
        scene.removeEntities(old.entities)
        assetLoader.destroyAsset(old)
        asset = null
        loading = false
        bounds = null
        fitPoints = emptyList()
    }

    /** World-space corners of each renderable's bounding box: a close silhouette for fitting. */
    private fun meshBoxCorners(a: FilamentAsset): List<Vec3> {
        val rm = engine.renderableManager
        val tm = engine.transformManager
        val box = Box()
        val m = FloatArray(16)
        val points = ArrayList<Vec3>(a.renderableEntities.size * 8)
        for (e in a.renderableEntities) {
            val ri = rm.getInstance(e)
            if (ri == 0) continue
            rm.getAxisAlignedBoundingBox(ri, box)
            tm.getWorldTransform(tm.getInstance(e), m)
            val c = box.center
            val h = box.halfExtent
            for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) for (sz in intArrayOf(-1, 1)) {
                val x = c[0] + sx * h[0]
                val y = c[1] + sy * h[1]
                val z = c[2] + sz * h[2]
                // Column-major 4x4 matrix.
                points += Vec3(
                    (m[0] * x + m[4] * y + m[8] * z + m[12]).toDouble(),
                    (m[1] * x + m[5] * y + m[9] * z + m[13]).toDouble(),
                    (m[2] * x + m[6] * y + m[10] * z + m[14]).toDouble(),
                )
            }
        }
        return points
    }

    // ---- Frame ---------------------------------------------------------------------------

    private fun drawFrame(frameTimeNanos: Long): Boolean {
        if (destroyed) return true
        val sc = swapChain ?: return true
        if (viewportWidth == 0 || viewportHeight == 0) return true

        if (loading) {
            resourceLoader.asyncUpdateLoad()
            if (resourceLoader.asyncGetLoadProgress() >= 1f) loading = false
        }
        if (!renderer.beginFrame(sc, frameTimeNanos)) {
            Log.d(TAG, "beginFrame skipped, retry on next vsync")
            return false
        }
        renderer.render(view)
        renderer.endFrame()

        val now = SystemClock.uptimeMillis()
        val s = _stats.value
        Log.d(TAG, "frame #${s.framesDrawn + 1} ${viewportWidth}x$viewportHeight loading=$loading")
        _stats.value = s.copy(
            framesDrawn = s.framesDrawn + 1,
            lastFrameUptimeMs = now,
            firstSceneFrameMs = s.firstSceneFrameMs
                ?: if (asset != null && !loading) now - loadStartedAt else null,
            loading = loading,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
        )
        if (settleFrames > 0) settleFrames--
        return !loading && settleFrames == 0
    }

    private fun updateCamera() {
        if (viewportWidth == 0 || viewportHeight == 0) return
        val s = CameraRig.solve(cameraSetup, bounds, viewportWidth, viewportHeight, stableArea, fitPoints)
        camera.setProjection(s.fovDeg, s.aspect, s.near, s.far, Camera.Fov.VERTICAL)
        camera.lookAt(
            s.eye.x, s.eye.y, s.eye.z,
            s.target.x, s.target.y, s.target.z,
            s.up.x, s.up.y, s.up.z,
        )
        // Filament's shift is expressed in viewport fractions and doubled internally into NDC.
        camera.setShift(s.shiftNdcX * FILAMENT_SHIFT_SCALE, s.shiftNdcY * FILAMENT_SHIFT_SCALE)
        camera.setFocusDistance(s.distance.toFloat())
    }

    private fun applyExposure() {
        val ev = preset.ev100 + if (darkMode) 1.0 else 0.0 // higher EV100 = darker image
        val shutter = 1f / 125f
        val aperture = sqrt(2.0.pow(ev) * shutter).toFloat()
        camera.setExposure(aperture, shutter, 100f)
    }

    private fun destroySwapChain() {
        swapChain?.let {
            engine.destroySwapChain(it)
            engine.flushAndWait()
        }
        swapChain = null
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        scheduler.stop()
        scope.cancel()
        destroySwapChain()
        clearAsset()

        resourceLoader.destroy()
        assetLoader.destroy()
        materialProvider.destroyMaterials()
        materialProvider.destroy()

        engine.destroyEntity(sunEntity)
        engine.destroySkybox(skybox)
        engine.destroyIndirectLight(indirectLight)
        engine.destroyColorGrading(colorGrading)
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        entityManager.destroy(sunEntity)
        entityManager.destroy(cameraEntity)
        engine.destroy()
    }

    companion object {
        private const val TAG = "SceneRenderer"
        private const val FILAMENT_SHIFT_SCALE = 0.5
        private const val SURFACE_SETTLE_FRAMES = 3

        /** Direction the light travels. Azimuth 0 = −Z ("north"), 90 = +X ("east"). */
        fun sunDirection(azimuthDeg: Double, elevationDeg: Double): FloatArray {
            val az = Math.toRadians(azimuthDeg)
            val el = Math.toRadians(elevationDeg)
            return floatArrayOf(
                (-sin(az) * cos(el)).toFloat(),
                (-sin(el)).toFloat(),
                (cos(az) * cos(el)).toFloat(),
            )
        }
    }
}
