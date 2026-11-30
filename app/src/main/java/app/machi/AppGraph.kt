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
import app.machi.data.weather.OpenMeteoApi
import app.machi.data.weather.WeatherCache
import app.machi.data.weather.WeatherRepository
import app.machi.data.weatherDataStore
import app.machi.scene.Lighting
import app.machi.scene.lightingFlow
import app.machi.settings.DebugOverridesRepository
import app.machi.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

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

    /** The chosen city (the first one until the user picks another). */
    val city: StateFlow<City> = settings.settings
        .map { cities.resolve(it.cityId) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, cities.resolve(null))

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

    /** Time-of-day lighting for [city]: weather sun times, debug phase override, host dark theme. */
    fun lighting(city: City, darkMode: Flow<Boolean>): Flow<Lighting> = lightingFlow(
        presets = city.presets,
        weather = weather.state,
        phaseOverride = debug.overrides.map { it.phase },
        darkMode = darkMode,
    )
}

val Context.appGraph: AppGraph get() = (applicationContext as MachiApp).graph
