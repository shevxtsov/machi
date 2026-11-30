package app.machi.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.machi.scene.DayPhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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

    @Test fun releaseBuildIgnoresOverrides() = runTest(UnconfinedTestDispatcher()) {
        val file = tmp.root.resolve("debug2.preferences_pb")
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val release = DebugOverridesRepository(store, backgroundScope, enabled = false)
        release.setPhase(DayPhase.DAY)
        assertNull(release.overrides.value.phase)
        assertNull(store.data.first()[androidx.datastore.preferences.core.stringPreferencesKey("phase")])
    }
}
