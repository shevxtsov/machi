package app.machi.data.weather

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.machi.scene.Observation
import app.machi.scene.SceneThresholds
import app.machi.scene.WeatherHistory
import app.machi.scene.WeatherMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** Persistence of the scene's weather history. */
interface WeatherMemoryStore {
    suspend fun read(): WeatherMemory?
    suspend fun write(memory: WeatherMemory)
}

/** Stored next to the weather cache, as JSON. */
class DataStoreWeatherMemoryStore(private val store: DataStore<Preferences>) : WeatherMemoryStore {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun read(): WeatherMemory? {
        val raw = store.data.first()[KEY] ?: return null
        return try {
            json.decodeFromString(WeatherMemory.serializer(), raw)
        } catch (e: Exception) {
            Log.w(TAG, "Dropping unreadable weather history", e)
            null
        }
    }

    override suspend fun write(memory: WeatherMemory) {
        store.edit { it[KEY] = json.encodeToString(WeatherMemory.serializer(), memory) }
    }

    private companion object {
        const val TAG = "WeatherMemoryStore"
        val KEY = stringPreferencesKey("scene_memory")
    }
}

/**
 * Feeds every new weather observation into [WeatherHistory] (snow hysteresis, wet hold) and
 * keeps the result in DataStore, so snow lying before a restart is still there after it.
 * Application-level, shared by Android Auto and the phone preview.
 */
class WeatherHistoryRepository(
    private val store: WeatherMemoryStore,
    weather: Flow<WeatherState?>,
    thresholds: Flow<SceneThresholds>,
    scope: CoroutineScope,
) {
    private val _memory = MutableStateFlow<WeatherMemory?>(null)

    /** Null until the stored history has been read: the scene waits for it, so snow does not pop in later. */
    val memory: StateFlow<WeatherMemory?> = _memory.asStateFlow()

    init {
        scope.launch {
            _memory.value = try {
                store.read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot read weather history", e)
                null
            } ?: WeatherMemory()
            combine(weather.filterNotNull(), thresholds) { w, th -> w to th }.collect { (w, th) ->
                val current = _memory.value ?: WeatherMemory()
                val next = WeatherHistory.observe(current, Observation.of(w), th)
                if (next != current) {
                    _memory.value = next
                    persist(next)
                }
            }
        }
    }

    private suspend fun persist(m: WeatherMemory) {
        try {
            store.write(m)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cannot persist weather history", e)
        }
    }

    private companion object {
        const val TAG = "WeatherHistory"
    }
}
