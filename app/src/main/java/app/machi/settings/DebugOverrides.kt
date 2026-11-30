package app.machi.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.machi.scene.DayPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Debug overrides shared by Android Auto and the phone preview (same DataStore), so a phase
 * picked on the phone shows up in DHU too. M3 has only the time-of-day phase; M4 adds weather,
 * temperature, date, motion and thermal overrides and a full debug screen.
 */
data class DebugOverrides(
    /** Fixed time-of-day phase instead of the one computed from sunrise and sunset; null = automatic. */
    val phase: DayPhase? = null,
)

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
            store.data
                .map { p -> DebugOverrides(phase = p[KEY_PHASE]?.let { runCatching { DayPhase.valueOf(it) }.getOrNull() }) }
                .stateIn(scope, SharingStarted.Eagerly, DebugOverrides())
        }

    fun setPhase(phase: DayPhase?) {
        if (!enabled) return
        scope.launch {
            store.edit { if (phase == null) it.remove(KEY_PHASE) else it[KEY_PHASE] = phase.name }
        }
    }

    private companion object {
        val KEY_PHASE = stringPreferencesKey("phase")
    }
}
