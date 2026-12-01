package app.machi.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.machi.data.car.MotionState
import app.machi.render.ThermalLevel
import app.machi.scene.DayPhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class DebugOverridesTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test fun phaseOverrideIsStoredAndCleared() = runTest(UnconfinedTestDispatcher()) {
        val file = tmp.root.resolve("debug.preferences_pb")
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = DebugOverridesRepository(store, backgroundScope, enabled = true)
        repo.setPhase(DayPhase.GOLDEN)
        assertEquals(DayPhase.GOLDEN, repo.overrides.first { it.phase != null }.phase)
        repo.setPhase(null)
        assertNull(repo.overrides.first { it.phase == null }.phase)
    }

    @Test fun everyOverrideSurvivesARestart() = runTest(UnconfinedTestDispatcher()) {
        val file = tmp.root.resolve("debug3.preferences_pb")
        val all = DebugOverrides(
            phase = DayPhase.DUSK, wmo = 73, tempC = -0.5, cloudCover = 85, date = LocalDate.of(2026, 4, 2),
            motion = MotionState.STOPPED, thermal = ThermalLevel.WARM, showFps = true,
        )
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = DebugOverridesRepository(store, backgroundScope, enabled = true)
        repo.update { all }
        assertEquals(all, repo.overrides.first { it.wmo != null })
        assertTrue(all.overridesWeather)
        assertTrue(all.active)

        // Clearing keeps the FPS overlay, everything else goes back to automatic.
        repo.clear()
        val cleared = repo.overrides.first { it.wmo == null }
        assertEquals(DebugOverrides(showFps = true), cleared)
        assertFalse(cleared.active)
        assertFalse(cleared.overridesWeather)
    }

    @Test fun releaseBuildIgnoresOverrides() = runTest(UnconfinedTestDispatcher()) {
        val file = tmp.root.resolve("debug2.preferences_pb")
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val release = DebugOverridesRepository(store, backgroundScope, enabled = false)
        release.setPhase(DayPhase.DAY)
        release.update { it.copy(wmo = 95, tempC = -10.0) }
        assertNull(release.overrides.value.phase)
        assertNull(release.overrides.value.wmo)
        assertTrue(store.data.first().asMap().isEmpty())
    }
}
