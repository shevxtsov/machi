package app.machi.data.weather

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Persistence for the last successful response and the request log. */
interface WeatherStore {
    suspend fun readLast(): WeatherState?
    suspend fun writeLast(state: WeatherState)
    suspend fun readLog(): List<WeatherRequestRecord>
    suspend fun writeLog(log: List<WeatherRequestRecord>)
}

/** DataStore-backed cache: lets the app show weather (with its age) without network. */
class WeatherCache(private val store: DataStore<Preferences>) : WeatherStore {

    private val json = Json { ignoreUnknownKeys = true }
    private val logSerializer = ListSerializer(WeatherRequestRecord.serializer())

    override suspend fun readLast(): WeatherState? = read(KEY_LAST) {
        json.decodeFromString(WeatherState.serializer(), it)
    }

    override suspend fun writeLast(state: WeatherState) {
        store.edit { it[KEY_LAST] = json.encodeToString(WeatherState.serializer(), state) }
    }

    override suspend fun readLog(): List<WeatherRequestRecord> =
        read(KEY_LOG) { json.decodeFromString(logSerializer, it) } ?: emptyList()

    override suspend fun writeLog(log: List<WeatherRequestRecord>) {
        store.edit { it[KEY_LOG] = json.encodeToString(logSerializer, log) }
    }

    private suspend fun <T> read(key: Preferences.Key<String>, decode: (String) -> T): T? {
        val raw = store.data.first()[key] ?: return null
        return try {
            decode(raw)
        } catch (e: Exception) {
            Log.w(TAG, "Dropping unreadable cache entry ${key.name}", e)
            null
        }
    }

    private companion object {
        const val TAG = "WeatherCache"
        val KEY_LAST = stringPreferencesKey("last_weather")
        val KEY_LOG = stringPreferencesKey("request_log")
    }
}
