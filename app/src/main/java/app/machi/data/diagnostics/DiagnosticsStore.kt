package app.machi.data.diagnostics

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class FieldRecord(val name: String, val status: String, val value: String? = null)

/** First status of every CarInfo field at session start — "what does this car give us". */
@Serializable
data class CarDiagnosticsRecord(
    val recordedAtEpochMs: Long,
    val carApiLevel: Int,
    val fields: List<FieldRecord>,
)

/** "Last diagnostics" in DataStore so it can be read on the phone after the drive. */
class DiagnosticsStore(private val store: DataStore<Preferences>) {
    private val json = Json { ignoreUnknownKeys = true }

    val lastCarDiagnostics: Flow<CarDiagnosticsRecord?> = store.data.map { p ->
        p[KEY_CAR]?.let { raw ->
            runCatching { json.decodeFromString(CarDiagnosticsRecord.serializer(), raw) }
                .onFailure { Log.w(TAG, "Unreadable diagnostics", it) }
                .getOrNull()
        }
    }

    suspend fun saveCarDiagnostics(record: CarDiagnosticsRecord) {
        store.edit { it[KEY_CAR] = json.encodeToString(CarDiagnosticsRecord.serializer(), record) }
    }

    private companion object {
        const val TAG = "DiagnosticsStore"
        val KEY_CAR = stringPreferencesKey("last_car_diagnostics")
    }
}
