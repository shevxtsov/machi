package app.machi.data.weather

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.machi.scene.SceneThresholds
import app.machi.scene.SnowLevel
import app.machi.scene.WeatherHistory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherHistoryRepositoryTest {

    @get:Rule val tmp = TemporaryFolder()

    private val t0 = 1_780_000_000_000L

    private fun weather(wmo: Int, temp: Double, at: Long) = WeatherState(
        tempC = temp, apparentC = temp, wmo = wmo, isDay = true, cloudCover = 90, precipMm = 0.0, rainMm = 0.0,
        showersMm = 0.0, snowfallCm = 0.0, windKmh = 3.0, sunriseEpochMs = null, sunsetEpochMs = null,
        fetchedAtEpochMs = at, coordinates = Coordinates(34.65, 135.51), timezone = "Asia/Tokyo",
    )

    private fun repo(scope: CoroutineScope, file: File, weather: MutableStateFlow<WeatherState?>) =
        WeatherHistoryRepository(
            DataStoreWeatherMemoryStore(PreferenceDataStoreFactory.create(scope = scope) { file }),
            weather, MutableStateFlow(SceneThresholds()), scope,
        )

    @Test fun everyNewObservationGoesIntoTheHistory() = runTest(UnconfinedTestDispatcher()) {
        val weather = MutableStateFlow<WeatherState?>(null)
        val r = repo(backgroundScope, tmp.root.resolve("w1.preferences_pb"), weather)
        weather.value = weather(73, -3.0, t0)
        weather.value = weather(3, 1.0, t0 + 15 * 60_000L)
        val m = r.memory.filterNotNull().first { it.lastAtMs == t0 + 15 * 60_000L }
        assertEquals(SnowLevel.HEAVY, m.snow)
        assertEquals(t0 + 15 * 60_000L, m.snowKeptAtMs)
        assertNull(m.wetAtMs)
    }

    @Test fun snowSurvivesARestart() = runTest(UnconfinedTestDispatcher()) {
        val file = tmp.root.resolve("w2.preferences_pb")
        val firstScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job())
        val first = repo(firstScope, file, MutableStateFlow(weather(73, -3.0, t0)))
        first.memory.filterNotNull().first { it.snow == SnowLevel.HEAVY }
        firstScope.coroutineContext[Job]!!.cancelAndJoin()

        // A new process: the same cached weather is seen again and must not change anything.
        val again = repo(backgroundScope, file, MutableStateFlow(weather(73, -3.0, t0)))
        val loaded = again.memory.filterNotNull().first()
        assertEquals(SnowLevel.HEAVY, loaded.snow)
        assertEquals(t0, loaded.lastAtMs)
        assertEquals(SnowLevel.HEAVY, WeatherHistory.snow(loaded, t0 + 60_000L, SceneThresholds()))
    }
}
