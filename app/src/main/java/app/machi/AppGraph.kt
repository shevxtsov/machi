package app.machi

import android.content.Context
import app.machi.data.diagnostics.DiagnosticsStore
import app.machi.data.diagnosticsDataStore
import app.machi.data.location.LocationProvider
import app.machi.data.location.weatherLocations
import app.machi.data.settingsDataStore
import app.machi.data.weather.OpenMeteoApi
import app.machi.data.weather.WeatherCache
import app.machi.data.weather.WeatherRepository
import app.machi.data.weatherDataStore
import app.machi.render.SceneAssets
import app.machi.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map

/**
 * Application-level objects shared by Android Auto and the phone app. Things that need a
 * CarContext (CarDataRepository) live in the Session instead.
 */
class AppGraph(context: Context) {
    private val app = context.applicationContext

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = SettingsRepository(app.settingsDataStore, scope)
    val diagnostics = DiagnosticsStore(app.diagnosticsDataStore)
    val location = LocationProvider(app)

    val weather = WeatherRepository(
        api = OpenMeteoApi(),
        store = WeatherCache(app.weatherDataStore),
        locations = weatherLocations(
            source = settings.settings.map { it.weatherSource },
            devicePositions = location::positions,
            sceneCity = SceneAssets.CITY_COORDINATES,
            restart = location.permissionVersion,
        ),
        scope = scope,
    )
}

val Context.appGraph: AppGraph get() = (applicationContext as MachiApp).graph
