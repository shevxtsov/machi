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
import app.machi.data.car.CarDataRepository
import app.machi.render.LiveMode
import app.machi.render.SceneRenderer
import app.machi.render.followCity
import app.machi.scene.weatherKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
 * The city follows the settings (M6): a city chosen in Android Auto or on the phone replaces the
 * scene, its light and camera, the card panel title and (in "weather in the scene's city" mode) the
 * weather without restarting anything. The main screen stays the same screen and only refreshes its
 * template; while the settings screen is on top, the new title is simply there when the user comes back.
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

    override fun onCreateScreen(intent: Intent): Screen {
        darkMode.value = carContext.isDarkMode
        // The scene is loaded by followCity below, as soon as the stored city is known.
        val sceneRenderer = SceneRenderer(carContext)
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
            // While visible the scene follows the chosen city, its weather, time of day, debug
            // overrides, the host theme, and the debug camera tuned on the phone (debug builds only,
            // so DHU shows the same view).
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                sceneRenderer.followCity(
                    city = graph.sceneCity,
                    frames = { graph.scene(it, darkMode) },
                    cameraOverride = { graph.debugCamera.pose(it.id) },
                ) { _, frame -> liveMode.setWeather(frame.state.weatherKey) }
            }
        }

        val main = MainScreen(
            carContext = carContext,
            sceneTitle = sceneTitle,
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

    /** The card panel title: the scene name of the chosen city. */
    private val sceneTitle by lazy {
        graph.city.map { it.sceneTitle }.stateIn(lifecycleScope, SharingStarted.Eagerly, graph.city.value.sceneTitle)
    }

    private fun settingsScreen(): Screen = SettingsScreen(
        carContext = carContext,
        settings = graph.settings,
        city = graph.city,
        cityScreen = ::cityScreen,
        diagnosticsScreen = ::diagnosticsScreen,
    )

    private fun cityScreen(): Screen = CityScreen(carContext, graph.cities.cities, graph.city, graph.settings::setCity)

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
