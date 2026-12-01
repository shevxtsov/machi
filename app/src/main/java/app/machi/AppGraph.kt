package app.machi

import android.content.Context
import app.machi.city.AndroidAssetSource
import app.machi.city.City
import app.machi.city.CityRegistry
import app.machi.data.debugDataStore
import app.machi.data.diagnostics.DiagnosticsStore
import app.machi.data.diagnosticsDataStore
import app.machi.data.location.LocationProvider
import app.machi.data.location.weatherLocations
import app.machi.data.settingsDataStore
import app.machi.data.weather.DataStoreWeatherMemoryStore
import app.machi.data.weather.OpenMeteoApi
import app.machi.data.weather.WeatherCache
import app.machi.data.weather.WeatherHistoryRepository
import app.machi.data.weather.WeatherRepository
import app.machi.data.weatherDataStore
import app.machi.debug.DebugCamera
import app.machi.debug.DebugLab
import app.machi.render.LiveRegistry
import app.machi.render.ThermalLog
import app.machi.render.ThermalMonitor
import app.machi.scene.SceneFrame
import app.machi.scene.sceneFlow
import app.machi.settings.DebugOverridesRepository
import app.machi.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.File

/**
 * Application-level objects shared by Android Auto and the phone app. Things that need a
 * CarContext (CarDataRepository) live in the Session instead.
 */
class AppGraph(context: Context) {
    private val app = context.applicationContext

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = SettingsRepository(app.settingsDataStore, scope)
    val debug = DebugOverridesRepository(app.debugDataStore, scope, enabled = BuildConfig.DEBUG)
    val diagnostics = DiagnosticsStore(app.diagnosticsDataStore)
    val location = LocationProvider(app)

    /** Cities found in assets/cities/ (city.json files are small; read once). */
    val cities = CityRegistry(AndroidAssetSource(app.assets))

    /**
     * The chosen city (the first one by id until the user picks another). Starts with that first
     * city while the settings are being read: fine for titles and lists, not for loading a scene.
     */
    val city: StateFlow<City> = settings.settings
        .map { cities.resolve(it.cityId) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, cities.resolve(null))

    /**
     * The chosen city for the renderers (M6): only stored choices, so a cold start loads the scene
     * of the city that was picked last, not the default one first.
     */
    val sceneCity: Flow<City> = settings.stored
        .map { cities.resolve(it.cityId) }
        .distinctUntilChanged()

    val weather = WeatherRepository(
        api = OpenMeteoApi(),
        store = WeatherCache(app.weatherDataStore),
        locations = weatherLocations(
            source = settings.settings.map { it.weatherSource },
            devicePositions = location::positions,
            sceneCity = city.map { it.coordinates },
            restart = location.permissionVersion,
        ),
        scope = scope,
    )

    /** Snow hysteresis and the wet hold: history of real weather observations, persisted. */
    val weatherHistory = WeatherHistoryRepository(
        store = DataStoreWeatherMemoryStore(app.weatherDataStore),
        weather = weather.state,
        thresholds = city.map { it.sceneConfig.thresholds },
        scope = scope,
    )

    /** Live modes of the Android Auto surface and the phone preview (M5). */
    val live = LiveRegistry()

    /**
     * Heat, headroom and battery → quality level, shared by Android Auto and the phone; runs while
     * a scene is visible. The heat log (one line a minute) exists in debug builds only.
     */
    val thermal = ThermalMonitor(
        context = app,
        scope = scope,
        overrides = debug.overrides,
        live = live,
        log = if (BuildConfig.DEBUG) ThermalLog(File(app.filesDir, ThermalLog.FILE_NAME)) else null,
    )

    /** Debug overrides with their own weather history and "run all states" (idle in release). */
    val debugLab = DebugLab(scope, debug.overrides, weather.state, city)

    /** The debug camera of the phone preview, shared with Android Auto (in memory, debug builds only). */
    val debugCamera = DebugCamera(enabled = BuildConfig.DEBUG)

    /**
     * Static frames for [city]: weather and its history, time of day, debug overrides and the
     * host dark theme → SceneState → lighting. Waits for the stored history, so snow lying
     * before a restart is in the very first frame.
     */
    fun scene(city: City, darkMode: Flow<Boolean>): Flow<SceneFrame> = sceneFlow(
        presets = city.presets,
        config = city.sceneConfig,
        cityCoordinates = city.coordinates,
        weather = weather.state,
        memory = weatherHistory.memory.filterNotNull(),
        overrides = debugLab.sceneOverrides,
        darkMode = darkMode,
    )
}

val Context.appGraph: AppGraph get() = (applicationContext as MachiApp).graph
