package app.machi.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.machi.appGraph
import app.machi.city.City
import app.machi.data.car.CarDataRepository
import app.machi.render.LiveMode
import app.machi.render.SceneRenderer
import app.machi.scene.weatherKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * One Android Auto session. Owns what needs the CarContext: the renderer for the car surface
 * and the CarInfo wrapper. While the app is not visible (ON_STOP) rendering, weather polling
 * and the time-of-day timer stop.
 *
 * Live mode (M5): [LiveMode] follows CarDataRepository's motion — STOPPED (5 s below 1 km/h) +
 * setting on + thermal allows → animation at 30 fps; any MOVING/UNKNOWN sample drops back to static
 * frames in the same callback. The speed listener runs while the main screen (or diagnostics) is
 * shown, as in M2; when no screen listens (settings open) motion is UNKNOWN and the scene is static.
 *
 * The city (scene, title, coordinates) is fixed for the session, like the card panel title.
 */
class MachiSession : Session() {

    private val graph by lazy { carContext.appGraph }
    private val darkMode = MutableStateFlow(false)
    private var renderer: SceneRenderer? = null
    private var surfaceHost: CarSurfaceHost? = null
    private var releaseWeather: (() -> Unit)? = null
    private lateinit var carData: CarDataRepository
    private var live: LiveMode? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                renderer?.resume()
                releaseWeather = graph.weather.acquire()
            }

            override fun onStop(owner: LifecycleOwner) {
                renderer?.pause()
                releaseWeather?.invoke()
                releaseWeather = null
            }

            override fun onDestroy(owner: LifecycleOwner) {
                live?.close()
                live = null
                surfaceHost?.unregister()
                surfaceHost = null
                renderer?.destroy()
                renderer = null
            }
        })
    }

    private lateinit var city: City

    override fun onCreateScreen(intent: Intent): Screen {
        city = graph.city.value
        darkMode.value = carContext.isDarkMode
        val sceneRenderer = SceneRenderer(carContext).also { it.loadCity(city) }
        renderer = sceneRenderer
        surfaceHost = CarSurfaceHost(carContext, sceneRenderer).also { it.register() }
        carData = CarDataRepository(carContext, graph.diagnostics, lifecycleScope)
        val liveMode = LiveMode(
            name = LIVE_NAME,
            scope = lifecycleScope,
            motion = carData.motion,
            settings = graph.settings.settings,
            thermal = graph.thermal,
            overrides = graph.debug.overrides,
            registry = graph.live,
            apply = sceneRenderer::setLive,
        )
        live = liveMode
        // Added after the objects exist; a lifecycle already STARTED replays ON_START here.
        // The CarInfo listeners are not taken here: the permission screen may still be on top, and
        // the main screen subscribes once it is visible (M2 card rules).
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = liveMode.setVisible(true)

            override fun onStop(owner: LifecycleOwner) = liveMode.setVisible(false)
        })
        lifecycleScope.launch {
            // The debug camera tuned on the phone (debug builds only), so DHU shows the same view.
            graph.debugCamera.pose(city.id).collect(sceneRenderer::setCameraOverride)
        }
        lifecycleScope.launch {
            // The scene follows weather, time of day, debug overrides and the host theme while visible.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.scene(city, darkMode).collect {
                    sceneRenderer.setFrame(it)
                    liveMode.setWeather(it.state.weatherKey)
                }
            }
        }

        val main = MainScreen(
            carContext = carContext,
            sceneTitle = city.sceneTitle,
            carData = carData,
            weather = graph.weather.state,
            onRefreshWeather = graph.weather::refresh,
            settingsScreen = ::settingsScreen,
        )
        val missing = CarPermissions.missing(carContext)
        if (missing.isEmpty()) return main
        // Permission screen on top; the main screen subscribes to CarInfo once it is visible.
        carContext.getCarService(ScreenManager::class.java).push(main)
        return PermissionScreen(carContext, missing) { graph.location.onPermissionMaybeChanged() }
    }

    private fun settingsScreen(): Screen =
        SettingsScreen(carContext, graph.settings, city.name, ::diagnosticsScreen)

    private fun diagnosticsScreen(): Screen = DiagnosticsScreen(
        carContext = carContext,
        carData = carData,
        weather = graph.weather.state,
        weatherStatus = graph.weather.status,
        carApiLevel = carData::carApiLevel,
        thermalStatus = { DiagnosticsText.thermal(graph.thermal.state.value) },
        liveStatus = { live?.status?.value?.let(DiagnosticsText::live) ?: "—" },
    )

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        // Host dark theme by day: −1 EV and a darker background (see LightingMixer).
        darkMode.value = carContext.isDarkMode
    }

    private companion object {
        const val LIVE_NAME = "car"
    }
}
