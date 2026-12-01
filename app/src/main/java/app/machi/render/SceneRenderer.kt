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
import app.machi.scene.lerpTo
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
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
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Counters for the debug UI and for checking that the GPU idles between events. */
data class RenderStats(
    val framesDrawn: Long = 0,
    val lastFrameUptimeMs: Long = 0,
    /** Time from [SceneRenderer.loadCity] to the first frame with the scene and its IBL fully loaded. */
    val firstSceneFrameMs: Long? = null,
    val loading: Boolean = false,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    /** CPU time of the last frame (scene update + beginFrame → endFrame), ms. */
    val lastFrameCpuMs: Float = 0f,
    val mode: FrameMode = FrameMode.ON_DEMAND,
    /** Target rate while animated. */
    val targetFps: Int = 0,
    /** Measured rate over the last second while animated (published once a second). */
    val fps: Float = 0f,
    /** CPU time per frame over the last second while animated: average and worst, ms. */
    val cpuAvgMs: Float = 0f,
    val cpuMaxMs: Float = 0f,
    /** The city on screen (its id) and Filament's object counts after it went on screen. */
    val cityId: String? = null,
    val engine: EngineCounts? = null,
)

/**
 * What the engine holds, counted by Filament itself. Taken when a city goes on screen: switching
 * cities back and forth must give the same numbers for the same city, or something leaks.
 */
data class EngineCounts(
    val entities: Int,
    val renderables: Int,
    val vertexBuffers: Int,
    val indexBuffers: Int,
    val bufferObjects: Int,
    val textures: Int,
    val materials: Int,
    val indirectLights: Int,
    val colorGradings: Int,
    /** Machi's own material instances (foliage and snow) on the shown scene. */
    val ownInstances: Int,
) {
    override fun toString() =
        "entities $entities (renderables $renderables), VB $vertexBuffers, IB $indexBuffers, BO $bufferObjects, " +
            "textures $textures, materials $materials, IBL $indirectLights, gradings $colorGradings, own MI $ownInstances"
}

/**
 * Filament renderer for one surface (Android Auto surface or the phone preview SurfaceView).
 *
 * All methods must be called on the main thread: the car host delivers SurfaceCallback there,
 * and Choreographer frames arrive there too. File IO happens on Dispatchers.IO.
 *
 * Two frame modes ([setLive]):
 * - ON_DEMAND (default, always while driving): a frame is drawn only when something changes —
 *   surface, stable area, scene state (weather, time of day), end of loading — and every change
 *   applies at once. Post-processing per the spec's static column: MSAA ×4, bloom only at night
 *   (strength 0.15), AgX with a ColorGrading per preset, no SSAO/SSR, one shadow cascade 1024²
 *   with PCF and LiSPSM. Depth of field only if the city's camera sets `focusM` (Osaka's
 *   street-level view does not).
 *
 * The camera stands where city.json puts it, a few storeys up in the street ([CameraRig]); the
 * view is framed into the stable area by the lens alone. In debug builds the phone preview can
 * override it ([setCameraOverride]).
 * - ANIMATED (parked, M5): 30 fps (20 when warm). Rain and snow particles, swaying trees, and
 *   every change of the scene moves there over 3 s — light, materials, snow settling or melting
 *   in patches, particles fading in and out. DOF fades out, bloom runs at a reduced resolution, dynamic
 *   resolution 0.6–1.0 ([RenderQuality]). Leaving it snaps everything to its final state and
 *   draws one static frame.
 *
 * Weather changes the scene only through material parameters, light, fog and the ready snow
 * layers (SNOW_ROOF_*, SNOW_GROUND_*); geometry is never replaced. Night lights are emissive
 * materials, no point lights. Materials, ColorGradings and IBLs are created when a city loads;
 * a steady animated frame only sets a few parameters.
 *
 * The city can change at any time ([loadCity], M6): the new one loads behind the one on screen
 * and replaces it in a single frame, in either mode; see [CitySwitch]. [followCity] keeps a
 * renderer on the city chosen in the settings.
 */
class SceneRenderer(
    context: Context,
    clock: FrameClock = ChoreographerFrameClock(),
) : CityScene<City, SceneFrame> {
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
    private val filamentCamera: Camera = engine.createCamera(cameraEntity)
    private val sunEntity = entityManager.create()
    private val materialProvider = UbershaderProvider(engine)
    private val assetLoader = AssetLoader(engine, materialProvider, entityManager)
    private val resourceLoader = ResourceLoader(engine, true)
    private val iblLibrary = IblLibrary(engine)
    private val customMaterials = CustomMaterials(engine)
    private val snow = SnowLayers(engine, scene)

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
    private val dofOptions = View.DepthOfFieldOptions().apply {
        enabled = false
        cocScale = DOF_COC_SCALE
        filter = View.DepthOfFieldOptions.Filter.MEDIAN
        // Half resolution: at full resolution the first frame on a software GPU took ~1 s longer.
        nativeResolution = false
    }

    /** The city's camera asks for depth of field (city.json `camera.focusM` > 0). */
    private var dofWanted = false
    private val msaaOptions = View.MultiSampleAntiAliasingOptions()
    private val dynResOptions = View.DynamicResolutionOptions()
    private val frameRateOptions = Renderer.FrameRateOptions()
    private val displayInfo = Renderer.DisplayInfo()

    private var swapChain: SwapChain? = null
    private var asset: FilamentAsset? = null
    private var materials: MaterialController? = null
    private var foliage: FoliageMaterials? = null
    private var precipitation: PrecipitationLayer? = null
    private var loadJob: Job? = null
    private var loadStartedAt = 0L

    /** The city on screen and the one loading behind it (M6); see [CitySwitch]. */
    private val cities = CitySwitch<City, SceneFrame>()

    /** A city's scene created and streaming its textures; it goes on screen when complete. */
    private class PendingScene(val city: City, val asset: FilamentAsset, val table: GlbMaterialTable?)

    private var pending: PendingScene? = null

    /** The shown city's camera from city.json; the debug camera ([CitySwitch.override]) wins over it. */
    private var cameraSetup = CameraSetup()
    private var bounds: SceneBounds? = null

    /**
     * A frame was asked for ([requestFrame]). While a new city loads behind the shown one, vsyncs
     * only drive the loader; a frame is drawn only when one is owed (or while animated).
     */
    private var frameOwed = false
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var stableArea: PixelRect? = null
    private var destroyed = false

    /** Target of the scene (the latest frame) and what is on screen now. */
    private var lighting: Lighting? = null
    private var sceneState: SceneState? = null
    private var shownLighting: Lighting? = null

    /** A parked transition from [transitionFrom] to [lighting], with its elapsed time. */
    private var transitionFrom: Lighting? = null
    private var transitionMs = 0L

    /** Materials move on their own 3 s clock (a state change may come without a lighting change). */
    private var materialsMs = TRANSITION_MS

    private var framesDrawn = 0L

    // ---- Live mode (M5) ------------------------------------------------------------------

    private var live = LiveDecision()
    private var quality = RenderQuality.of(FrameMode.ON_DEMAND, ThermalLevel.NORMAL)
    private val sway = Ramp(0f)
    private val dofWeight = Ramp(1f)
    private val bloomWeight = Ramp(1f)
    private val precip = PrecipFader()

    /** Animation clock: seconds, wrapped at the shaders' WRAP so float precision never degrades. */
    private var animTime = 0f
    private var lastAnimFrameNanos = 0L
    private var precipColorsDirty = true

    /** Once-a-second statistics while animated. */
    private var windowStartNanos = 0L
    private var windowFrames = 0
    private var windowCpuNanos = 0L
    private var windowCpuMaxNanos = 0L

    /** Frames Filament skipped (beginFrame false: the GPU is behind) in the current window. */
    private var windowSkipped = 0
    private var windowVsyncStart = 0L

    /** For the fog: where the composition's subject is (the focus distance) and the far plane. */
    private var focusDistance = 0.0
    private var farDistance = 0.0

    /** Skybox colour actually set (after the AgX pre-compensation): the fog uses the same colour. */
    private val skyboxColor = FloatArray(3)
    private val fogColor = FloatArray(3)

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
        view.setCamera(filamentCamera)
        view.setColorGrading(defaultGrading)
        view.setShadowType(View.ShadowType.PCF)
        view.setAmbientOcclusionOptions(View.AmbientOcclusionOptions().apply { enabled = false })
        view.setScreenSpaceReflectionsOptions(View.ScreenSpaceReflectionsOptions().apply { enabled = false })
        view.setDepthOfFieldOptions(dofOptions)
        bloomOptions.enabled = false
        bloomOptions.strength = BLOOM_STRENGTH
        fogOptions.color = fogColor
        applyQuality()

        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1f, 0.96f, 0.9f)
            .intensity(100_000f)
            .direction(0f, -1f, 0f)
            .castShadows(true)
            .shadowOptions(
                LightManager.ShadowOptions().apply {
                    mapSize = 1024
                    shadowCascades = 1
                    // The camera stands a few storeys up in the street: LiSPSM spends the map's
                    // texels near the eye (the shrine, the trees), the far skyline gets fewer.
                    lispsm = true
                    shadowNearHint = SHADOW_NEAR_HINT
                    shadowFarHint = SHADOW_FAR_HINT
                    shadowFar = SHADOW_FAR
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

    /** Area not covered by the card panel; the city's view is framed into it. */
    fun setStableArea(area: PixelRect?) {
        if (destroyed || area == stableArea) return
        stableArea = area
        updateCamera()
        requestFrame()
    }

    /**
     * Debug camera (the phone preview's gestures, debug builds only) of the city last passed to
     * [loadCity]: replaces its city.json camera until set back to null. Each change is one frame;
     * nothing is drawn while it stays put. [loadCity] forgets it: a pose never moves to another city.
     */
    override fun setCameraOverride(setup: CameraSetup?) {
        if (destroyed) return
        val before = camera
        if (!cities.cameraOverride(setup) || camera == before) return
        updateCamera()
        requestFrame()
    }

    /** The camera in use: the debug one, or the city's. */
    val camera: CameraSetup get() = cities.override ?: cameraSetup

    fun setVisibleArea(area: PixelRect?) {
        visibleArea = area
    }

    fun pause() = scheduler.pause()

    fun resume() = scheduler.resume()

    fun requestFrame() {
        if (destroyed) return
        frameOwed = true
        scheduler.requestFrame()
    }

    // ---- Live mode ------------------------------------------------------------------------

    /**
     * Frame mode, rate and quality from the [AnimationPolicy]. Leaving ANIMATED takes effect in
     * this call: transitions jump to their end, particles and sway stop, depth of field is back,
     * and exactly one static frame follows on the next vsync.
     */
    fun setLive(decision: LiveDecision) {
        if (destroyed || decision == live) return
        val wasAnimated = live.animated
        live = decision
        quality = RenderQuality.of(decision.mode, decision.thermal)
        applyQuality()
        if (decision.animated) {
            sway.target = 1f
            dofWeight.target = if (quality.depthOfField) 1f else 0f
            bloomWeight.target = if (quality.bloom) 1f else 0f
            if (!wasAnimated) {
                lastAnimFrameNanos = 0L
                windowStartNanos = 0L
                Log.i(TAG, "live: ANIMATED ${decision.fps} fps (${decision.thermal})")
            }
            scheduler.setAnimated(decision.fps)
        } else {
            if (wasAnimated) Log.i(TAG, "live: ON_DEMAND (${decision.reason})")
            snapToStatic()
            // The one static frame after the animation is owed even while a city loads behind.
            if (wasAnimated) frameOwed = true
            scheduler.setOnDemand()
        }
        publishMode()
    }

    /** Every parked transition to its end, no particles, trees at rest: a plain static frame. */
    private fun snapToStatic() {
        finishTransition()
        sway.target = 0f
        sway.snap()
        foliage?.setMotion(animTime, 0f)
        dofWeight.target = if (quality.depthOfField) 1f else 0f
        dofWeight.snap()
        applyDof()
        bloomWeight.target = if (quality.bloom) 1f else 0f
        bloomWeight.snap()
        shownLighting?.let(::applyBloom)
        snow.snap()
        precip.step(0, animated = false)
        precipitation?.show(scene, false)
    }

    private fun applyQuality() {
        val q = quality
        msaaOptions.enabled = q.msaa
        msaaOptions.sampleCount = 4
        view.setMultiSampleAntiAliasingOptions(msaaOptions)
        view.setAntiAliasing(if (q.fxaa) View.AntiAliasing.FXAA else View.AntiAliasing.NONE)
        dynResOptions.enabled = q.dynamicResolution
        dynResOptions.minScale = q.minScale
        dynResOptions.maxScale = q.maxScale
        view.setDynamicResolutionOptions(dynResOptions)
        bloomOptions.resolution = q.bloomResolution
        view.setBloomOptions(bloomOptions)
        // Dynamic resolution aims at the frame interval of the animation (in vsyncs).
        val refresh = 1e9f / scheduler.vsyncPeriodNanos
        displayInfo.refreshRate = refresh
        renderer.setDisplayInfo(displayInfo)
        frameRateOptions.interval = if (live.animated && live.fps > 0) max(1, (refresh / live.fps).roundToInt()) else 1
        renderer.setFrameRateOptions(frameRateOptions)
    }

    // ---- City loading ---------------------------------------------------------------------

    /**
     * Shows [city]: at start-up, and again whenever the chosen city changes (M6, no restart).
     * Asking for the city already shown or loading does nothing, so it can be called on every
     * emission of the chosen city.
     *
     * Files are read on IO; the asset, IBLs, own materials and one ColorGrading per preset are
     * created on the main thread, and the textures stream in on the following vsyncs. The scene on
     * screen — the background colour at start-up, the previous city later — stays until the new
     * scene is complete, then the scene, light, camera, gradings and the frame computed for the
     * new city all change in one frame. Its frames and debug camera that arrive meanwhile wait
     * ([CitySwitch]). The old city's asset, its foliage and snow material instances, gradings and
     * the IBL sets nobody uses any more are destroyed at that moment.
     */
    override fun loadCity(city: City) {
        if (destroyed) return
        when (cities.request(city, sceneOnScreen = asset != null)) {
            CitySwitch.Request.SAME -> return
            CitySwitch.Request.BACK -> {
                // Back to the city on screen: drop the half-loaded one, nothing changes on screen.
                cancelLoad()
                Log.i(TAG, "City ${city.id}: back before the other one loaded")
                _stats.value = _stats.value.copy(loading = false)
                return
            }
            CitySwitch.Request.LOAD_NOW -> {
                cancelLoad()
                enterCity(city, frame = null)
            }
            CitySwitch.Request.LOAD_BEHIND -> cancelLoad()
        }
        Log.i(TAG, "City ${city.id}: loading ${city.scenePath}")
        loadStartedAt = SystemClock.uptimeMillis()
        _stats.value = _stats.value.copy(firstSceneFrameMs = null, loading = true)
        // Every set the lighting may pick, day_overcast included (clouds swap it in), is created
        // while the city loads: switching presets later never allocates.
        val iblNames = LightingMixer.iblSets(city.presets) - iblLibrary.names
        val needMaterials = !customMaterials.loaded
        loadJob = scope.launch {
            val glb = async(Dispatchers.IO) {
                readAsset(city.scenePath)?.let { bytes -> bytes to readMaterialTable(bytes, city.scenePath) }
            }
            val ibls = withContext(Dispatchers.IO) {
                iblNames.mapNotNull { name -> readAsset(CityRegistry.iblPath(name))?.let { name to it } }.toMap()
            }
            val materialFiles = if (!needMaterials) emptyMap() else withContext(Dispatchers.IO) {
                CustomMaterials.FILES.mapNotNull { path -> readAsset(path)?.let { path to it } }.toMap()
            }
            if (destroyed) return@launch
            iblLibrary.create(ibls)
            createCustomMaterials(materialFiles)
            // At start-up the city is already "on screen" (background only): its IBL is in now.
            if (!cities.switching) lighting?.let { showLighting(it) }
            val loaded = glb.await()
            if (destroyed) return@launch
            val newAsset = loaded?.let { (bytes, _) -> createAsset(bytes, city.scenePath) }
            if (newAsset == null) {
                // No scene to show: the city still takes over, with its background only.
                putOnScreen(city, null, null)
                requestFrame()
                return@launch
            }
            pending = PendingScene(city, newAsset, loaded.second)
            // Vsyncs drive the loader; no frame is drawn for it until the scene is complete.
            scheduler.requestFrame()
        }
    }

    /** Drops a city that is still loading (its asset was never in the scene). */
    private fun cancelLoad() {
        loadJob?.cancel()
        loadJob = null
        val p = pending ?: return
        pending = null
        resourceLoader.asyncCancelLoad()
        assetLoader.destroyAsset(p.asset)
    }

    /** Advances the loading scene and puts it on screen once complete. True while it still loads. */
    private fun pumpLoad(): Boolean {
        val p = pending ?: return false
        resourceLoader.asyncUpdateLoad()
        if (resourceLoader.asyncGetLoadProgress() < 1f) return true
        pending = null
        putOnScreen(p.city, p.asset, p.table)
        // Drawn in this very vsync (we are inside drawFrame): one frame for the switch, not two.
        frameOwed = true
        return false
    }

    private val loadingCity: Boolean get() = pending != null || loadJob?.isActive == true

    /**
     * The loaded city goes on screen in one go: the old scene out (and destroyed), the new one in
     * with the frame and debug camera held for it, its gradings and camera. The caller owes the frame.
     */
    private fun putOnScreen(city: City, newAsset: FilamentAsset?, table: GlbMaterialTable?) {
        clearAsset()
        if (cities.switching) {
            val held = cities.swap()
            enterCity(city, held)
        }
        if (newAsset != null) installAsset(newAsset, table, city.scenePath)
        retainIbls(city)
        val counts = engineCounts()
        Log.i(TAG, "City ${city.id} on screen after ${SystemClock.uptimeMillis() - loadStartedAt} ms: $counts")
        _stats.value = _stats.value.copy(cityId = city.id, engine = counts)
    }

    /** The city's own look at once: ColorGradings of its presets, its camera, the frame made for it. */
    private fun enterCity(city: City, frame: SceneFrame?) {
        cameraSetup = city.camera
        createGradings(city)
        // A switch is not a weather change: no 3 s transition from the old city's light.
        transitionFrom = null
        materialsMs = TRANSITION_MS
        if (frame != null) {
            lighting = frame.lighting
            sceneState = frame.state
        }
        lighting?.let { showLighting(it) }
        updateCamera()
    }

    /** IBL sets are shared by all cities; the ones the shown city never uses are destroyed. */
    private fun retainIbls(city: City) {
        val keep = LightingMixer.iblSets(city.presets)
        if (shownLighting?.ibl !in keep) scene.setIndirectLight(fallbackIbl)
        iblLibrary.retain(keep)
    }

    private fun engineCounts() = EngineCounts(
        entities = scene.entityCount,
        renderables = scene.renderableCount,
        vertexBuffers = engine.vertexBufferCount,
        indexBuffers = engine.indexBufferCount,
        bufferObjects = engine.bufferObjectCount,
        textures = engine.textureCount,
        materials = engine.materialCount,
        indirectLights = engine.indirectLightCount,
        colorGradings = engine.colorGradingCount,
        ownInstances = (foliage?.count ?: 0) + snow.instanceCount,
    )

    private fun createCustomMaterials(files: Map<String, ByteArray>) {
        if (files.isEmpty()) return
        customMaterials.create(files)
        if (precipitation == null) {
            precipitation = customMaterials.precipitation?.let { PrecipitationLayer(engine, it) }
        }
        Log.i(
            TAG,
            "Own materials: foliage=${customMaterials.foliage != null} precipitation=${precipitation != null} " +
                "snow=${customMaterials.snow != null}",
        )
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

    /** Original material values from the .glb (pure Kotlin, read on IO with the file). */
    private fun readMaterialTable(bytes: ByteArray, name: String): GlbMaterialTable? = try {
        GlbMaterials.parse(bytes)
    } catch (e: Exception) {
        Log.e(TAG, "Cannot read materials of $name", e)
        null
    }

    /** The asset with its buffers, textures starting to stream in; not in the scene yet. */
    private fun createAsset(bytes: ByteArray, name: String): FilamentAsset? {
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buffer.put(bytes).flip()
        val newAsset = assetLoader.createAsset(buffer)
        if (newAsset == null) {
            Log.e(TAG, "gltfio could not parse $name")
            return null
        }
        if (!resourceLoader.asyncBeginLoad(newAsset)) {
            Log.e(TAG, "gltfio could not load the resources of $name")
            assetLoader.destroyAsset(newAsset)
            return null
        }
        newAsset.releaseSourceData()
        return newAsset
    }

    /** A complete asset goes into the scene with its own materials, snow layers and bounds. */
    private fun installAsset(newAsset: FilamentAsset, table: GlbMaterialTable?, name: String) {
        // Snow layers go in and out with the weather; FX boxes (the precipitation volume) are never drawn.
        val names = newAsset.entities.associateWith { newAsset.getName(it) }
        val visible = newAsset.entities.filter { e -> names[e].let { !SceneNodes.isSnow(it) && !SceneNodes.isFx(it) } }
            .toIntArray()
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
        // Own foliage material first, so the controller tints (and sways) those instances.
        foliage = if (table != null) customMaterials.foliage?.let { FoliageMaterials(engine, it) }?.also { it.install(newAsset, table) } else null
        snow.set(
            roofEntities = newAsset.entities.filter { SceneNodes.isSnowRoof(names[it]) }.toIntArray(),
            groundEntities = newAsset.entities.filter { SceneNodes.isSnowGround(names[it]) }.toIntArray(),
            material = customMaterials.snow,
            asset = newAsset,
            table = table,
        )
        materials = table?.let { MaterialController(engine, newAsset, it) }
        // Bounds of what is drawn (snow and FX boxes aside): they set the far plane.
        bounds = boundsOf(meshBoxCorners(newAsset, visible.toHashSet()))
        setPrecipVolume(newAsset, names)
        Log.i(
            TAG,
            "Loaded $name: ${newAsset.entities.size} entities, ${visible.size} in scene, " +
                "foliage ${foliage?.count ?: 0}, bounds=$bounds",
        )
        lighting?.let { showLighting(it) }
        sceneState?.let { applyStateNow(it) }
        // A new scene shows its snow as it is (no settling in patches, even while animated).
        snow.snap()
        updateCamera()
    }

    /** FX_PRECIP_VOLUME's world transform, or the block's box up to 40 m when the scene has none. */
    private fun setPrecipVolume(a: FilamentAsset, names: Map<Int, String?>) {
        val layer = precipitation ?: return
        val fx = a.entities.firstOrNull { names[it] == SceneNodes.FX_PRECIP_VOLUME }
        val m = FloatArray(16)
        if (fx != null) {
            val tm = engine.transformManager
            tm.getWorldTransform(tm.getInstance(fx), m)
        } else {
            val b = bounds ?: return
            val top = max(b.center.y + b.halfExtent.y, FALLBACK_PRECIP_TOP)
            m[0] = b.halfExtent.x.toFloat()
            m[5] = (top / 2).toFloat()
            m[10] = b.halfExtent.z.toFloat()
            m[12] = b.center.x.toFloat()
            m[13] = (top / 2).toFloat()
            m[14] = b.center.z.toFloat()
            m[15] = 1f
            Log.w(TAG, "No ${SceneNodes.FX_PRECIP_VOLUME} in the scene: particles fill the block's box")
        }
        layer.setVolume(m)
    }

    /**
     * The shown asset out of the scene and destroyed with everything made for it: gltfio's
     * entities, buffers, textures and material instances (destroyAsset), then Machi's foliage and
     * snow instances that replaced some of them. Its load has always finished: an asset goes into
     * the scene only when complete.
     */
    private fun clearAsset() {
        val old = asset ?: return
        resourceLoader.evictResourceData()
        // Snow nodes are the asset's entities too: all of them leave the scene here.
        scene.removeEntities(old.entities)
        assetLoader.destroyAsset(old)
        foliage?.clear()
        foliage = null
        snow.clear()
        asset = null
        materials = null
        bounds = null
    }

    /** World-space corners of each visible renderable's box. */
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

    // ---- Scene state and lighting ------------------------------------------------------------

    /**
     * New scene state and lighting. Ignored when nothing changed, so equal inputs cost no frame.
     * In static mode the change applies at once and exactly one frame is drawn; while animated
     * it moves there over 3 s from whatever is on screen now. A frame is always for the city last
     * passed to [loadCity]; while that city loads behind another one, it waits and goes on screen
     * with its scene.
     */
    override fun setFrame(frame: SceneFrame) {
        if (destroyed || !cities.frame(frame)) return
        val lightingChanged = frame.lighting != lighting
        val stateChanged = frame.state != sceneState
        if (!lightingChanged && !stateChanged) return
        lighting = frame.lighting
        sceneState = frame.state
        val shown = shownLighting
        if (live.animated && shown != null) {
            if (lightingChanged) {
                transitionFrom = shown
                transitionMs = 0L
            }
            if (stateChanged) {
                materials?.beginTransition(frame.state)
                materialsMs = 0L
                snow.setTarget(frame.state.snow)
                precip.setTarget(frame.state.precipitation)
            }
        } else {
            if (lightingChanged) showLighting(frame.lighting)
            if (stateChanged) applyStateNow(frame.state)
        }
        requestFrame()
    }

    private fun applyStateNow(s: SceneState) {
        materials?.apply(s)
        snow.setTarget(s.snow)
        precip.setTarget(s.precipitation)
        if (!live.animated) snow.snap()
    }

    private fun finishTransition() {
        transitionFrom = null
        lighting?.let { if (it != shownLighting) showLighting(it) }
        materialsMs = TRANSITION_MS
        materials?.step(1f)
    }

    /** Puts [l] on screen (the target, or a step of a parked transition when [quiet]). */
    private fun showLighting(l: Lighting, quiet: Boolean = false) {
        shownLighting = l
        // The Skybox is tone-mapped like the scene: feed it the colour AgX turns into the preset's.
        val bg = AgxInverse.skyboxColorFor(l.background.toArray())
        skybox.setColor(bg[0], bg[1], bg[2], 1f)
        bg.copyInto(skyboxColor, endIndex = 3)
        precipColorsDirty = true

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
        applyBloom(l)
        applyFog(quiet)
    }

    /** Night bloom from the preset, times the quality weight (WARM fades it out while animated). */
    private fun applyBloom(l: Lighting) {
        val w = l.bloom.coerceIn(0f, 1f) * bloomWeight.eased
        val on = w > 0.01f
        if (on == bloomOptions.enabled && !on) return
        bloomOptions.enabled = on
        bloomOptions.strength = BLOOM_STRENGTH * w
        view.setBloomOptions(bloomOptions)
    }

    private fun applyDof() {
        val w = if (dofWanted) dofWeight.eased else 0f
        val on = w > 0.001f
        if (on == dofOptions.enabled && dofOptions.cocScale == DOF_COC_SCALE * w) return
        dofOptions.enabled = on
        dofOptions.cocScale = DOF_COC_SCALE * w
        view.setDepthOfFieldOptions(dofOptions)
    }

    /**
     * Filament fog in the background colour. Like the flat Skybox colour, the fog colour is
     * used as is (pre-exposed; only `fogColorFromIbl` would scale it by the IBL), so the fog
     * gets exactly the Skybox colour and the far streets and the skyline fade into the sky.
     * The fog starts some way in front of the composition's subject (the street right under
     * the window stays clear) and is cut off at the far plane, so the background is untouched.
     */
    private fun applyFog(quiet: Boolean = false) {
        val l = shownLighting
        if (l == null || l.fogDensity <= 0.0 || focusDistance <= 0.0) {
            if (fogOptions.enabled) {
                fogOptions.enabled = false
                view.setFogOptions(fogOptions)
            }
            return
        }
        skyboxColor.copyInto(fogColor)
        fogOptions.color = fogColor
        fogOptions.density = l.fogDensity.toFloat()
        fogOptions.maximumOpacity = l.fogMaxOpacity
        fogOptions.distance = (focusDistance * FOG_START).toFloat()
        fogOptions.cutOffDistance = farDistance.toFloat()
        fogOptions.height = 0f
        fogOptions.heightFalloff = FOG_HEIGHT_FALLOFF
        fogOptions.inScatteringSize = -1f
        fogOptions.fogColorFromIbl = false
        fogOptions.enabled = true
        view.setFogOptions(fogOptions)
        if (!quiet) {
            Log.d(
                TAG,
                "fog density=${fogOptions.density} max=${fogOptions.maximumOpacity} from=${fogOptions.distance} " +
                    "cut=${fogOptions.cutOffDistance} colour=${fogColor.joinToString { "%.3f".format(it) }}",
            )
        }
    }

    /**
     * Exposure with a fixed aperture: the aperture also drives depth of field, so the
     * "miniature" blur stays the same at any EV; the shutter carries the exposure.
     */
    private fun applyExposure(ev100: Double) {
        val shutter = (APERTURE.toDouble().pow(2) / 2.0.pow(ev100)).toFloat()
        filamentCamera.setExposure(APERTURE, shutter, 100f)
    }

    // ---- Frame ---------------------------------------------------------------------------

    /** One animated step: clock, transitions, ramps, particles. Only parameters change here. */
    private fun animate(frameTimeNanos: Long) {
        val dtNanos = if (lastAnimFrameNanos == 0L) 0L else (frameTimeNanos - lastAnimFrameNanos).coerceIn(0L, MAX_STEP_NANOS)
        lastAnimFrameNanos = frameTimeNanos
        val dtMs = dtNanos / 1_000_000L
        animTime = (animTime + dtNanos / 1e9f) % PrecipMesh.WRAP_SECONDS

        val from = transitionFrom
        val to = lighting
        if (from != null && to != null) {
            transitionMs += dtMs
            val p = transitionMs.toFloat() / TRANSITION_MS
            if (p >= 1f) {
                transitionFrom = null
                showLighting(to, quiet = true)
            } else {
                showLighting(from.lerpTo(to, ease(p)), quiet = true)
            }
        }
        if (materialsMs < TRANSITION_MS) {
            materialsMs = (materialsMs + dtMs).coerceAtMost(TRANSITION_MS)
            materials?.step(ease(materialsMs.toFloat() / TRANSITION_MS))
        }

        sway.step(dtMs)
        foliage?.setMotion(animTime, sway.eased)
        if (dofWeight.step(dtMs)) applyDof()
        if (bloomWeight.step(dtMs)) shownLighting?.let(::applyBloom)
        snow.step(dtMs)

        precip.step(dtMs, animated = true)
        val layer = precipitation ?: return
        layer.show(scene, precip.visible)
        if (precip.visible) {
            if (precipColorsDirty) {
                layer.setColors(PrecipLook.rainColor(skyboxColor), PrecipLook.snowColor(skyboxColor))
                precipColorsDirty = false
            }
            layer.update(animTime, precip.intensity, precip.kind)
        }
    }

    private fun drawFrame(frameTimeNanos: Long): Boolean {
        if (destroyed) return true
        val sc = swapChain ?: return true
        if (viewportWidth == 0 || viewportHeight == 0) return true

        val started = System.nanoTime()
        // A loading city: textures stream in on vsyncs; when complete it goes on screen (and owes a frame).
        val stillLoading = pumpLoad()
        val animated = live.animated
        if (stillLoading && !animated && !frameOwed && settleFrames == 0) {
            // Only the loader runs: the screen keeps its last frame (the previous city, or the background).
            engine.flush()
            return false
        }
        if (animated) animate(frameTimeNanos)
        if (!renderer.beginFrame(sc, frameTimeNanos)) {
            if (animated) windowSkipped++ else Log.d(TAG, "beginFrame skipped, retry on next vsync")
            return false
        }
        renderer.render(view)
        renderer.endFrame()
        frameOwed = false
        val cpuNanos = System.nanoTime() - started

        if (animated) {
            countAnimatedFrame(frameTimeNanos, cpuNanos)
        } else {
            publishStaticFrame(cpuNanos)
        }
        if (settleFrames > 0) settleFrames--
        // The animation loop keeps drawing anyway; a static frame asks for a retry while settling
        // a new surface or while a city loads (the loader needs the vsyncs).
        return animated || (!stillLoading && settleFrames == 0)
    }

    private fun publishStaticFrame(cpuNanos: Long) {
        framesDrawn++
        val now = SystemClock.uptimeMillis()
        val s = _stats.value
        val loading = loadingCity
        val sceneReady = asset != null && !loading && shownLighting?.let { iblLibrary[it.ibl] != null } == true
        Log.d(TAG, "frame #$framesDrawn ${viewportWidth}x$viewportHeight loading=$loading")
        val first = s.firstSceneFrameMs ?: if (sceneReady) (now - loadStartedAt).also {
            Log.i(TAG, "First frame of ${cities.shown?.id}: $it ms after loadCity")
        } else null
        _stats.value = s.copy(
            framesDrawn = framesDrawn,
            lastFrameUptimeMs = now,
            firstSceneFrameMs = first,
            loading = !sceneReady,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            lastFrameCpuMs = cpuNanos / 1e6f,
            mode = FrameMode.ON_DEMAND,
            targetFps = 0,
            fps = 0f,
        )
    }

    /** Animated frames are counted, and published once a second (no allocation per frame). */
    private fun countAnimatedFrame(frameTimeNanos: Long, cpuNanos: Long) {
        framesDrawn++
        if (windowStartNanos == 0L) {
            windowVsyncStart = scheduler.animatedVsyncs
            windowStartNanos = frameTimeNanos
            windowFrames = 0
            windowCpuNanos = 0L
            windowCpuMaxNanos = 0L
        }
        windowFrames++
        windowCpuNanos += cpuNanos
        if (cpuNanos > windowCpuMaxNanos) windowCpuMaxNanos = cpuNanos
        val elapsed = frameTimeNanos - windowStartNanos
        if (elapsed < STATS_WINDOW_NANOS && _stats.value.mode == FrameMode.ANIMATED) return
        // Frames drawn after the first one span `elapsed`.
        val fps = if (elapsed > 0) (windowFrames - 1) * 1e9f / elapsed else 0f
        val avg = windowCpuNanos / 1e6f / windowFrames
        val worst = windowCpuMaxNanos / 1e6f
        val now = SystemClock.uptimeMillis()
        val s = _stats.value
        val sceneReady = asset != null && !loadingCity
        _stats.value = s.copy(
            framesDrawn = framesDrawn,
            lastFrameUptimeMs = now,
            firstSceneFrameMs = s.firstSceneFrameMs ?: if (sceneReady) now - loadStartedAt else null,
            loading = !sceneReady,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            lastFrameCpuMs = cpuNanos / 1e6f,
            mode = FrameMode.ANIMATED,
            targetFps = live.fps,
            fps = if (elapsed >= STATS_WINDOW_NANOS) fps else s.fps,
            cpuAvgMs = avg,
            cpuMaxMs = worst,
        )
        if (elapsed >= STATS_WINDOW_NANOS) {
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "animated: %.1f fps (target %d), CPU avg %.2f ms, max %.2f ms, GPU behind %d, vsync %d (%.1f ms), %dx%d, precip %s %.2f",
                    fps, live.fps, avg, worst, windowSkipped, scheduler.animatedVsyncs - windowVsyncStart,
                    scheduler.vsyncPeriodNanos / 1e6f, viewportWidth, viewportHeight, precip.kind, precip.intensity,
                ),
            )
            windowStartNanos = frameTimeNanos
            windowFrames = 1
            windowCpuNanos = cpuNanos
            windowCpuMaxNanos = cpuNanos
            windowSkipped = 0
            windowVsyncStart = scheduler.animatedVsyncs
        }
    }

    private fun publishMode() {
        val s = _stats.value
        _stats.value = s.copy(
            mode = live.mode,
            targetFps = live.fps,
            fps = if (live.animated) s.fps else 0f,
        )
    }

    private fun updateCamera() {
        if (viewportWidth == 0 || viewportHeight == 0) return
        val s = CameraRig.solve(camera, viewportWidth, viewportHeight, stableArea, bounds)
        filamentCamera.setProjection(s.fovDeg, s.aspect, s.near, s.far, Camera.Fov.VERTICAL)
        filamentCamera.lookAt(
            s.eye.x, s.eye.y, s.eye.z,
            s.target.x, s.target.y, s.target.z,
            s.up.x, s.up.y, s.up.z,
        )
        // Filament's shift is expressed in viewport fractions and doubled internally into NDC.
        filamentCamera.setShift(s.shiftNdcX * FILAMENT_SHIFT_SCALE, s.shiftNdcY * FILAMENT_SHIFT_SCALE)
        // Depth of field only when the city asks for it: sharp at its `focusM`.
        filamentCamera.setFocusDistance(s.focusDistance.toFloat())
        focusDistance = s.focusDistance
        farDistance = s.far
        dofWanted = s.depthOfField
        applyDof()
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
        cancelLoad()
        clearAsset()
        precipitation?.destroy(scene)
        precipitation = null

        resourceLoader.destroy()
        assetLoader.destroy()
        materialProvider.destroyMaterials()
        materialProvider.destroy()
        customMaterials.destroy()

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

        /**
         * Depth of field of a static frame, for a city whose camera sets `focusM`. The camera used
         * to stand ~450 m away with 400 here; at a ~45 m focus the same blur needs ~8× less, and
         * this is gentler still. Osaka's street-level view goes without (OPEN_QUESTIONS, camera).
         */
        private const val DOF_COC_SCALE = 12f

        /** Bloom at night (spec: strength 0.15). */
        const val BLOOM_STRENGTH = 0.15f

        /** Flat ambient term until the KTX IBL sets are loaded. */
        private const val FALLBACK_IBL_INTENSITY = 30_000f

        /** Fog starts at this share of the focus distance: the street under the window stays clear. */
        private const val FOG_START = 0.5

        /** LiSPSM hints and the shadow reach, m: crisp shadows from the shrine to the avenue. */
        private const val SHADOW_NEAR_HINT = 15f
        private const val SHADOW_FAR_HINT = 160f
        private const val SHADOW_FAR = 300f

        /** Fog thins out with height (per metre): a little denser in the streets than at the roofs. */
        private const val FOG_HEIGHT_FALLOFF = 0.004f

        /** Without FX_PRECIP_VOLUME the particles fill the block's box up to at least this height, m. */
        private const val FALLBACK_PRECIP_TOP = 40.0

        /** A long gap (a pause, a slow frame) advances the animation by at most this much. */
        private const val MAX_STEP_NANOS = 100_000_000L

        private const val STATS_WINDOW_NANOS = 1_000_000_000L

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
