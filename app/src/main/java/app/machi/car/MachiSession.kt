package app.machi.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.machi.appGraph
import app.machi.data.car.CarDataRepository
import app.machi.data.diagnostics.thermalStatusName
import app.machi.render.SceneAssets
import app.machi.render.SceneRenderer

/**
 * One Android Auto session. Owns what needs the CarContext: the renderer for the car surface
 * and the CarInfo wrapper. While the app is not visible (ON_STOP) rendering and weather polling stop.
 */
class MachiSession : Session() {

    private val graph by lazy { carContext.appGraph }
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

    override fun onCreateScreen(intent: Intent): Screen {
        val sceneRenderer = SceneRenderer(carContext).also {
            it.setDarkMode(carContext.isDarkMode)
            it.loadScene(SceneAssets.TEST_CUBE)
        }
        renderer = sceneRenderer
        surfaceHost = CarSurfaceHost(carContext, sceneRenderer).also { it.register() }
        carData = CarDataRepository(carContext, graph.diagnostics, lifecycleScope)

        val main = MainScreen(
            carContext = carContext,
            sceneTitle = SceneAssets.PLACEHOLDER_TITLE,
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
        SettingsScreen(carContext, graph.settings, SceneAssets.CITY_NAME, ::diagnosticsScreen)

    private fun diagnosticsScreen(): Screen = DiagnosticsScreen(
        carContext = carContext,
        carData = carData,
        weather = graph.weather.state,
        weatherStatus = graph.weather.status,
        carApiLevel = carData::carApiLevel,
        thermalStatus = { thermalStatusName(carContext) },
    )

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        renderer?.setDarkMode(carContext.isDarkMode)
    }
}
