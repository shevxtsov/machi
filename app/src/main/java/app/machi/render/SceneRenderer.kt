package app.machi.render

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import app.machi.city.City
import app.machi.city.CityRegistry
import app.machi.scene.DayPhase
import app.machi.scene.GradingSpec
import app.machi.scene.Lighting
import app.machi.scene.LightingMixer
import app.machi.scene.SceneFrame
import app.machi.scene.SceneState
import app.machi.scene.SnowLevel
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumMap
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Counters for the debug UI and for checking that the GPU idles between events. */
data class RenderStats(
    val framesDrawn: Long = 0,
    val lastFrameUptimeMs: Long = 0,
    /** Time from [SceneRenderer.loadCity] to the first frame with the scene and its IBL fully loaded. */
    val firstSceneFrameMs: Long? = null,
    val loading: Boolean = false,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    /** CPU time of the last frame (beginFrame → endFrame), ms. */
    val lastFrameCpuMs: Float = 0f,
)

/**
 * Filament renderer for one surface (Android Auto surface or the phone preview SurfaceView).
 *
 * All methods must be called on the main thread: the car host delivers SurfaceCallback there,
 * and Choreographer frames arrive there too. File IO happens on Dispatchers.IO.
 *
 * Static frames only (ON_DEMAND): a frame is drawn when something changes — surface, stable
 * area, scene state (weather, time of day), end of loading. Weather changes the scene only
 * through material parameters, light, fog and by adding or removing the ready snow layers
 * (SNOW_ROOF_*, SNOW_GROUND_*); geometry is never replaced. Post-processing follows the spec's table for static frames:
 * MSAA ×4, depth of field ("miniature" look, focused on the block centre), bloom only at
 * night (strength 0.15), AgX with a ColorGrading per preset, no SSAO/SSR, one shadow cascade
 * 1024² with PCF. Night lights are emissive materials, no point lights.
 */
class SceneRenderer(
    context: Context,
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
    private val iblLibrary = IblLibrary(engine)

    /** Neutral AgX grading until the city's presets are loaded. */
    private val defaultGrading: ColorGrading = ColorGrading.Builder().toneMapper(ToneMapper.Agx()).build(engine)
    private val gradings = EnumMap<DayPhase, ColorGrading>(DayPhase::class.java)

    /** Flat ambient term used until the KTX IBL sets are loaded. */
    private val fallbackIbl: IndirectLight = IndirectLight.Builder()
        .irradiance(1, floatArrayOf(0.78f, 0.82f, 0.9f))
        .intensity(FALLBACK_IBL_INTENSITY)
        .build(engine)

    /** Flat background colour (sun disc off); its colour is pre-compensated for AgX. */
    private val skybox: Skybox = Skybox.Builder().color(0f, 0f, 0f, 1f).build(engine)

    private val scope = MainScope()
    private val scheduler = FrameScheduler(clock, ::drawFrame)
    private val bloomOptions = View.BloomOptions()
    private val fogOptions = View.FogOptions()

    private var swapChain: SwapChain? = null
    private var asset: FilamentAsset? = null
    private var materials: MaterialController? = null
    private var loadJob: Job? = null
    private var loading = false
    private var loadStartedAt = 0L
    private var cameraSetup = CameraSetup()
    private var bounds: SceneBounds? = null
    private var fitPoints: List<Vec3> = emptyList()
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var stableArea: PixelRect? = null
    private var lighting: Lighting? = null
    private var sceneState: SceneState? = null
    private var destroyed = false

    /** Snow layers of the loaded asset and how much of it is in the scene now. */
    private var snowRoof = IntArray(0)
    private var snowGround = IntArray(0)
    private var snowShown = SnowLevel.NONE

    /** For the fog: camera distance to the block centre and the block's horizontal radius. */
    private var cameraDistance = 0.0
    private var blockRadius = 0.0

    /** Skybox colour actually set (after the AgX pre-compensation): the fog uses the same colour. */
    private val skyboxColor = FloatArray(3)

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
        view.setColorGrading(defaultGrading)
        view.setAntiAliasing(View.AntiAliasing.NONE)
        view.setMultiSampleAntiAliasingOptions(
            View.MultiSampleAntiAliasingOptions().apply { enabled = true; sampleCount = 4 },
        )
        view.setShadowType(View.ShadowType.PCF)
        view.setAmbientOcclusionOptions(View.AmbientOcclusionOptions().apply { enabled = false })
        view.setScreenSpaceReflectionsOptions(View.ScreenSpaceReflectionsOptions().apply { enabled = false })
        view.setDynamicResolutionOptions(View.DynamicResolutionOptions().apply { enabled = false })
        view.setDepthOfFieldOptions(
            View.DepthOfFieldOptions().apply {
                enabled = true
                cocScale = DOF_COC_SCALE
                filter = View.DepthOfFieldOptions.Filter.MEDIAN
                nativeResolution = false
            },
        )
        bloomOptions.enabled = false
        bloomOptions.strength = BLOOM_STRENGTH
        view.setBloomOptions(bloomOptions)

        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1f, 0.96f, 0.9f)
            .intensity(100_000f)
            .direction(0f, -1f, 0f)
            .castShadows(true)
            .shadowOptions(
                LightManager.ShadowOptions().apply {
                    mapSize = 1024
                    shadowCascades = 1
                    // LiSPSM is tuned by near/far hints of 1–100 m; the camera stands ~500 m away,
                    // so a plain orthographic map over the block works better.
                    lispsm = false
                },
            )
            .build(engine, sunEntity)
        scene.addEntity(sunEntity)
        scene.setIndirectLight(fallbackIbl)
        scene.setSkybox(skybox)
        applyExposure(15.0)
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

    fun pause() = scheduler.pause()

    fun resume() = scheduler.resume()

    fun requestFrame() {
        if (!destroyed) scheduler.requestFrame()
    }

    // ---- City loading ---------------------------------------------------------------------

    /**
     * Loads the city's .glb and the IBL sets its presets use. Files are read on IO; the asset,
     * IBLs and one ColorGrading per preset are created on the main thread; textures stream in
     * over the next frames. Until then the background colour is shown.
     */
    fun loadCity(city: City) {
        if (destroyed) return
        loadJob?.cancel()
        cameraSetup = city.camera
        loadStartedAt = SystemClock.uptimeMillis()
        _stats.value = _stats.value.copy(firstSceneFrameMs = null, loading = true)
        createGradings(city)
        lighting?.let(::applyLighting)
        // Every set the lighting may pick, day_overcast included (clouds swap it in), is created
        // here once: switching later never allocates.
        val iblNames = LightingMixer.iblSets(city.presets) - iblLibrary.names
        loadJob = scope.launch {
            val glb = async(Dispatchers.IO) { readAsset(city.scenePath) }
            val ibls = withContext(Dispatchers.IO) {
                iblNames.mapNotNull { name -> readAsset(CityRegistry.iblPath(name))?.let { name to it } }.toMap()
            }
            if (destroyed) return@launch
            iblLibrary.create(ibls)
            lighting?.let(::applyLighting)
            val bytes = glb.await() ?: return@launch
            if (destroyed) return@launch
            replaceAsset(bytes, city.scenePath)
        }
    }

    private fun readAsset(path: String): ByteArray? = try {
        assets.open(path).use { it.readBytes() }
    } catch (e: Exception) {
        Log.e(TAG, "Cannot read $path", e)
        null
    }

    private fun createGradings(city: City) {
        view.setColorGrading(defaultGrading)
        gradings.values.forEach(engine::destroyColorGrading)
        gradings.clear()
        for ((phase, preset) in city.presets) gradings[phase] = buildGrading(preset.grading)
    }

    private fun buildGrading(g: GradingSpec): ColorGrading = ColorGrading.Builder()
        .toneMapper(ToneMapper.Agx())
        .contrast(g.contrast)
        .saturation(g.saturation)
        .vibrance(g.vibrance)
        .whiteBalance(g.temperature, g.tint)
        .build(engine)

    private fun replaceAsset(bytes: ByteArray, name: String) {
        clearAsset()
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buffer.put(bytes).flip()
        val newAsset = assetLoader.createAsset(buffer)
        if (newAsset == null) {
            Log.e(TAG, "gltfio could not parse $name")
            return
        }
        resourceLoader.asyncBeginLoad(newAsset)
        newAsset.releaseSourceData()
        // Snow layers go in and out with the weather; the precipitation box (M5) is never drawn.
        val names = newAsset.entities.associateWith { newAsset.getName(it) }
        val visible = newAsset.entities.filter { e -> names[e].let { !SceneNodes.isSnow(it) && !SceneNodes.isFx(it) } }
            .toIntArray()
        snowRoof = newAsset.entities.filter { SceneNodes.isSnowRoof(names[it]) }.toIntArray()
        snowGround = newAsset.entities.filter { SceneNodes.isSnowGround(names[it]) }.toIntArray()
        snowShown = SnowLevel.NONE
        scene.addEntities(visible)
        // gltfio leaves shadows off; the block (snow included) casts and receives the sun's shadow.
        val rm = engine.renderableManager
        for (e in newAsset.renderableEntities) {
            val ri = rm.getInstance(e)
            if (ri == 0) continue
            rm.setCastShadows(ri, true)
            rm.setReceiveShadows(ri, true)
        }
        asset = newAsset
        loading = true
        materials = try {
            MaterialController(engine, newAsset, GlbMaterials.parse(bytes))
        } catch (e: Exception) {
            Log.e(TAG, "Cannot read materials of $name", e)
            null
        }
        // The camera fits the block without snow, so snow never moves the camera.
        fitPoints = meshBoxCorners(newAsset, visible.toHashSet())
        bounds = boundsOf(fitPoints)
        blockRadius = bounds?.let { sqrt(it.halfExtent.x * it.halfExtent.x + it.halfExtent.z * it.halfExtent.z) } ?: 0.0
        Log.i(
            TAG,
            "Loaded $name: ${newAsset.entities.size} entities, ${visible.size} in scene, " +
                "snow ${snowRoof.size}+${snowGround.size}, bounds=$bounds",
        )
        lighting?.let(::applyLighting)
        sceneState?.let(::applyState)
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
        materials = null
        snowRoof = IntArray(0)
        snowGround = IntArray(0)
        snowShown = SnowLevel.NONE
        loading = false
        bounds = null
        fitPoints = emptyList()
    }

    /** World-space corners of each visible renderable's box: a close silhouette for fitting. */
    private fun meshBoxCorners(a: FilamentAsset, visible: Set<Int>): List<Vec3> {
        val rm = engine.renderableManager
        val tm = engine.transformManager
        val box = Box()
        val m = FloatArray(16)
        val points = ArrayList<Vec3>(a.renderableEntities.size * 8)
        for (e in a.renderableEntities) {
            if (e !in visible) continue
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

    private fun boundsOf(points: List<Vec3>): SceneBounds? {
        if (points.isEmpty()) return null
        var lo = Vec3(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE)
        var hi = Vec3(-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        for (p in points) {
            lo = Vec3(min(lo.x, p.x), min(lo.y, p.y), min(lo.z, p.z))
            hi = Vec3(max(hi.x, p.x), max(hi.y, p.y), max(hi.z, p.z))
        }
        return SceneBounds((lo + hi) * 0.5, (hi - lo) * 0.5)
    }

    // ---- Lighting --------------------------------------------------------------------------

    /**
     * New scene state and lighting. Ignored when nothing changed, so equal inputs cost no frame;
     * otherwise exactly one frame is drawn (changes apply at once — smooth 3 s transitions
     * arrive with the live mode in M5).
     */
    fun setFrame(frame: SceneFrame) {
        if (destroyed) return
        val lightingChanged = frame.lighting != lighting
        val stateChanged = frame.state != sceneState
        if (!lightingChanged && !stateChanged) return
        if (lightingChanged) {
            lighting = frame.lighting
            applyLighting(frame.lighting)
        }
        if (stateChanged) {
            sceneState = frame.state
            applyState(frame.state)
        }
        requestFrame()
    }

    private fun applyState(s: SceneState) {
        materials?.apply(s)
        setSnow(s.snow)
    }

    /** SNOW_ROOF_* for LIGHT, plus SNOW_GROUND_* for HEAVY: whole nodes go in or out of the Scene. */
    private fun setSnow(level: SnowLevel) {
        if (level == snowShown) return
        val roofNow = level != SnowLevel.NONE
        val groundNow = level == SnowLevel.HEAVY
        val roofWas = snowShown != SnowLevel.NONE
        val groundWas = snowShown == SnowLevel.HEAVY
        if (roofNow != roofWas) if (roofNow) scene.addEntities(snowRoof) else scene.removeEntities(snowRoof)
        if (groundNow != groundWas) if (groundNow) scene.addEntities(snowGround) else scene.removeEntities(snowGround)
        snowShown = level
        Log.d(TAG, "snow $level")
    }

    private fun applyLighting(l: Lighting) {
        // The Skybox is tone-mapped like the scene: feed it the colour AgX turns into the preset's.
        val bg = AgxInverse.skyboxColorFor(l.background.toArray())
        skybox.setColor(bg[0], bg[1], bg[2], 1f)
        bg.copyInto(skyboxColor, endIndex = 3)

        val lm = engine.lightManager
        val sun = lm.getInstance(sunEntity)
        lm.setDirection(sun, sunDirection(l.sunAzimuthDeg, l.sunElevationDeg))
        lm.setColor(sun, l.sunColor.r, l.sunColor.g, l.sunColor.b)
        lm.setIntensity(sun, l.sunLux.toFloat())
        lm.setShadowCaster(sun, l.shadows)

        val ibl = iblLibrary[l.ibl] ?: fallbackIbl
        ibl.intensity = l.iblIntensity.toFloat()
        scene.setIndirectLight(ibl)

        applyExposure(l.ev100)
        view.setColorGrading(gradings[l.grading] ?: defaultGrading)
        materials?.setEmissive(l.emissive)

        val bloomOn = l.bloom > 0.01f
        if (bloomOn != bloomOptions.enabled || bloomOn) {
            bloomOptions.enabled = bloomOn
            bloomOptions.strength = BLOOM_STRENGTH * l.bloom.coerceIn(0f, 1f)
            view.setBloomOptions(bloomOptions)
        }
        applyFog()
    }

    /**
     * Filament fog in the background colour. Like the flat Skybox colour, the fog colour is
     * used as is (pre-exposed; only `fogColorFromIbl` would scale it by the IBL), so the fog
     * gets exactly the Skybox colour and far parts of the block fade into the background.
     * The fog starts in front of the block centre and is cut off behind the block, so the
     * background itself is never fogged.
     */
    private fun applyFog() {
        val l = lighting
        if (l == null || l.fogDensity <= 0.0 || cameraDistance <= 0.0) {
            if (fogOptions.enabled) {
                fogOptions.enabled = false
                view.setFogOptions(fogOptions)
            }
            return
        }
        fogOptions.color = skyboxColor.copyOf()
        fogOptions.density = l.fogDensity.toFloat()
        fogOptions.maximumOpacity = l.fogMaxOpacity
        fogOptions.distance = (cameraDistance - blockRadius * FOG_START).coerceAtLeast(0.0).toFloat()
        fogOptions.cutOffDistance = (cameraDistance + blockRadius * 2.0).toFloat()
        fogOptions.height = 0f
        fogOptions.heightFalloff = FOG_HEIGHT_FALLOFF
        fogOptions.inScatteringSize = -1f
        fogOptions.fogColorFromIbl = false
        fogOptions.enabled = true
        view.setFogOptions(fogOptions)
        Log.d(
            TAG,
            "fog density=${fogOptions.density} max=${fogOptions.maximumOpacity} from=${fogOptions.distance} " +
                "cut=${fogOptions.cutOffDistance} colour=${fogOptions.color.joinToString { "%.3f".format(it) }}",
        )
    }

    /**
     * Exposure with a fixed aperture: the aperture also drives depth of field, so the
     * "miniature" blur stays the same at any EV; the shutter carries the exposure.
     */
    private fun applyExposure(ev100: Double) {
        val shutter = (APERTURE.toDouble().pow(2) / 2.0.pow(ev100)).toFloat()
        camera.setExposure(APERTURE, shutter, 100f)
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
        val started = System.nanoTime()
        if (!renderer.beginFrame(sc, frameTimeNanos)) {
            Log.d(TAG, "beginFrame skipped, retry on next vsync")
            return false
        }
        renderer.render(view)
        renderer.endFrame()
        val cpuMs = (System.nanoTime() - started) / 1e6f

        val now = SystemClock.uptimeMillis()
        val s = _stats.value
        val sceneReady = asset != null && !loading && lighting?.let { iblLibrary[it.ibl] != null } == true
        Log.d(TAG, "frame #${s.framesDrawn + 1} ${viewportWidth}x$viewportHeight loading=$loading")
        _stats.value = s.copy(
            framesDrawn = s.framesDrawn + 1,
            lastFrameUptimeMs = now,
            firstSceneFrameMs = s.firstSceneFrameMs ?: if (sceneReady) now - loadStartedAt else null,
            loading = !sceneReady,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            lastFrameCpuMs = cpuMs,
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
        // Depth of field focuses on the block centre.
        camera.setFocusDistance(s.distance.toFloat())
        cameraDistance = s.distance
        applyFog()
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

        scene.setIndirectLight(null)
        iblLibrary.destroy()
        engine.destroyIndirectLight(fallbackIbl)
        scene.skybox = null
        engine.destroySkybox(skybox)
        engine.destroyEntity(sunEntity)
        gradings.values.forEach(engine::destroyColorGrading)
        engine.destroyColorGrading(defaultGrading)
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

        /** Fixed f-number: depth of field depends on it, exposure is set by the shutter. */
        private const val APERTURE = 2.8f

        /** Depth-of-field strength for the "miniature" look (tuned on the preview). */
        private const val DOF_COC_SCALE = 400f

        /** Bloom at night (spec: strength 0.15). */
        const val BLOOM_STRENGTH = 0.15f

        /** Flat ambient term until the KTX IBL sets are loaded. */
        private const val FALLBACK_IBL_INTENSITY = 30_000f

        /** Fog starts this share of the block radius in front of the block centre. */
        private const val FOG_START = 0.8

        /** Fog thins out with height (per metre): a little denser in the streets than at the roofs. */
        private const val FOG_HEIGHT_FALLOFF = 0.004f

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
