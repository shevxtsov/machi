package app.machi.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.machi.data.car.MotionState
import app.machi.render.ThermalLevel
import app.machi.scene.DayPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Debug overrides shared by Android Auto and the phone (same DataStore, same process), so a
 * state picked on the phone shows up in DHU too. Null = automatic. Release builds ignore them.
 */
data class DebugOverrides(
    /** Fixed time-of-day phase instead of the one computed from sunrise and sunset. */
    val phase: DayPhase? = null,
    /** WMO weather code instead of the real one (precipitation follows the code). */
    val wmo: Int? = null,
    val tempC: Double? = null,
    /** Cloud cover, %. */
    val cloudCover: Int? = null,
    /** Date for the season and sakura; the time of day is not affected. */
    val date: LocalDate? = null,
    /** Stored only: the live mode (M5) will read it. */
    val motion: MotionState? = null,
    /** Stored only: the ThermalGovernor (M5) will read it. */
    val thermal: ThermalLevel? = null,
    /** FPS and frame time over the preview. */
    val showFps: Boolean = false,
) {
    /** Any weather field is overridden: the scene then uses synthetic weather with its own history. */
    val overridesWeather: Boolean get() = wmo != null || tempC != null || cloudCover != null

    /** Something changes the picture or the behaviour (the FPS overlay does not count). */
    val active: Boolean get() = copy(showFps = false) != DebugOverrides()

    /** Everything back to automatic, keeping the FPS overlay as it is. */
    fun cleared(): DebugOverrides = DebugOverrides(showFps = showFps)
}

/** In release builds ([enabled] = false) overrides are never read or written. */
class DebugOverridesRepository(
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope,
    private val enabled: Boolean,
) {
    val overrides: StateFlow<DebugOverrides> =
        if (!enabled) {
            MutableStateFlow(DebugOverrides())
        } else {
            store.data.map(::decode).stateIn(scope, SharingStarted.Eagerly, DebugOverrides())
        }

    fun setPhase(phase: DayPhase?) = update { it.copy(phase = phase) }

    /** Atomic read-modify-write of all overrides. */
    fun update(transform: (DebugOverrides) -> DebugOverrides) {
        if (!enabled) return
        scope.launch { store.edit { p -> encode(transform(decode(p)), p) } }
    }

    fun clear() = update { it.cleared() }

    private companion object {
        val KEY_PHASE = stringPreferencesKey("phase")
        val KEY_WMO = intPreferencesKey("wmo")
        val KEY_TEMP = doublePreferencesKey("temp_c")
        val KEY_CLOUD = intPreferencesKey("cloud_cover")
        val KEY_DATE = stringPreferencesKey("date")
        val KEY_MOTION = stringPreferencesKey("motion")
        val KEY_THERMAL = stringPreferencesKey("thermal")
        val KEY_FPS = booleanPreferencesKey("show_fps")

        fun decode(p: Preferences) = DebugOverrides(
            phase = p[KEY_PHASE]?.let { runCatching { DayPhase.valueOf(it) }.getOrNull() },
            wmo = p[KEY_WMO],
            tempC = p[KEY_TEMP],
            cloudCover = p[KEY_CLOUD],
            date = p[KEY_DATE]?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            motion = p[KEY_MOTION]?.let { runCatching { MotionState.valueOf(it) }.getOrNull() },
            thermal = p[KEY_THERMAL]?.let { runCatching { ThermalLevel.valueOf(it) }.getOrNull() },
            showFps = p[KEY_FPS] ?: false,
        )

        fun encode(o: DebugOverrides, p: MutablePreferences) {
            p.put(KEY_PHASE, o.phase?.name)
            p.put(KEY_WMO, o.wmo)
            p.put(KEY_TEMP, o.tempC)
            p.put(KEY_CLOUD, o.cloudCover)
            p.put(KEY_DATE, o.date?.toString())
            p.put(KEY_MOTION, o.motion?.name)
            p.put(KEY_THERMAL, o.thermal?.name)
            p[KEY_FPS] = o.showFps
        }

        private fun <T> MutablePreferences.put(key: Preferences.Key<T>, value: T?) {
            if (value == null) remove(key) else this[key] = value
        }
    }
}
