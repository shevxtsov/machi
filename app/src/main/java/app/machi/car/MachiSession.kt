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
import app.machi.data.diagnostics.thermalStatusName
import app.machi.render.SceneRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * One Android Auto session. Owns what needs the CarContext: the renderer for the car surface
 * and the CarInfo wrapper. While the app is not visible (ON_STOP) rendering, weather polling
 * and the time-of-day timer stop.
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
        lifecycleScope.launch {
            // Lighting follows sun times, the debug phase and the host theme while the screen is visible.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.lighting(city, darkMode).collect { sceneRenderer.setLighting(it) }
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
        thermalStatus = { thermalStatusName(carContext) },
    )

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        // Host dark theme by day: −1 EV and a darker background (see LightingMixer).
        darkMode.value = carContext.isDarkMode
    }
}
