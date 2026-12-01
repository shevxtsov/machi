package app.machi.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Where weather comes from: the device position or the city shown in the scene. */
enum class WeatherSource { HERE, SCENE_CITY }

data class Settings(
    /** Chosen city folder; null = the first city found by CityRegistry. */
    val cityId: String? = null,
    /** Live mode while parked (milestone M5). */
    val animateWhenParked: Boolean = true,
    val weatherSource: WeatherSource = WeatherSource.HERE,
)

/** User settings in DataStore, shared by Android Auto and the phone app. */
class SettingsRepository(
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope,
) {
    /** The stored values only: the first one arrives once DataStore has been read (no defaults before). */
    val stored: Flow<Settings> = store.data.map { p ->
        Settings(
            cityId = p[KEY_CITY],
            animateWhenParked = p[KEY_ANIMATE] ?: true,
            weatherSource = p[KEY_WEATHER_SOURCE]
                ?.let { runCatching { WeatherSource.valueOf(it) }.getOrNull() }
                ?: WeatherSource.HERE,
        )
    }

    /** Starts with defaults and switches to the stored values as soon as they are read. */
    val settings: StateFlow<Settings> = stored.stateIn(scope, SharingStarted.Eagerly, Settings())

    fun setAnimateWhenParked(enabled: Boolean) = write { it[KEY_ANIMATE] = enabled }

    fun setWeatherSource(source: WeatherSource) = write { it[KEY_WEATHER_SOURCE] = source.name }

    fun setCity(id: String) = write { it[KEY_CITY] = id }

    private fun write(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        scope.launch { store.edit(block) }
    }

    private companion object {
        val KEY_CITY = stringPreferencesKey("city")
        val KEY_ANIMATE = booleanPreferencesKey("animate_when_parked")
        val KEY_WEATHER_SOURCE = stringPreferencesKey("weather_source")
    }
}
