package app.machi.data.weather

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherRepositoryTest {

    private val osaka = Coordinates(34.65, 135.51)
    private val kyoto = Coordinates(35.01, 135.77)
    private val min = 60_000L

    private class FakeStore(var last: WeatherState? = null) : WeatherStore {
        var log: List<WeatherRequestRecord> = emptyList()
        override suspend fun readLast() = last
        override suspend fun writeLast(state: WeatherState) { last = state }
        override suspend fun readLog() = log
        override suspend fun writeLog(log: List<WeatherRequestRecord>) { this.log = log }
    }

    private inner class FakeApi(private val scope: TestScope) : WeatherApi {
        val calls = mutableListOf<Pair<Long, Coordinates>>()
        var failuresLeft = 0
        override suspend fun fetch(coordinates: Coordinates): WeatherState {
            val t = scope.testScheduler.currentTime
            calls += t to coordinates
            if (failuresLeft > 0) {
                failuresLeft--
                throw IOException("offline")
            }
            return weather(t, coordinates)
        }
    }

    private fun weather(at: Long, c: Coordinates) = WeatherState(
        tempC = -7.0, apparentC = -10.0, wmo = 73, isDay = true, cloudCover = 90,
        precipMm = 0.2, rainMm = 0.0, showersMm = 0.0, snowfallCm = 0.3, windKmh = 10.0,
        sunriseEpochMs = null, sunsetEpochMs = null, fetchedAtEpochMs = at, coordinates = c, timezone = "Asia/Tokyo",
    )

    private fun TestScope.repo(
        api: FakeApi,
        store: FakeStore = FakeStore(),
        location: MutableStateFlow<WeatherLocation?> = MutableStateFlow(WeatherLocation(osaka, LocationSource.DEVICE)),
    ) = WeatherRepository(
        api = api,
        store = store,
        locations = location.filterNotNull(),
        scope = backgroundScope,
        now = { testScheduler.currentTime },
    )

    @Test fun nothingHappensWhileInactive() = runTest {
        val api = FakeApi(this)
        repo(api)
        advanceTimeBy(60 * min)
        assertTrue(api.calls.isEmpty())
    }

    @Test fun fetchesAtOnceWithoutCacheThenEvery15Minutes() = runTest {
        val api = FakeApi(this)
        val r = repo(api)
        val release = r.acquire()
        runCurrent()
        assertEquals(1, api.calls.size)
        assertNotNull(r.state.value)
        advanceTimeBy(14 * min)
        assertEquals(1, api.calls.size)
        advanceTimeBy(2 * min)
        assertEquals(2, api.calls.size)
        release()
        advanceTimeBy(60 * min)
        assertEquals("stops when released", 2, api.calls.size)
    }

    @Test fun freshCacheIsShownAndNotRefetched() = runTest {
        advanceTimeBy(100 * min)
        val api = FakeApi(this)
        val store = FakeStore(weather(testScheduler.currentTime - 5 * min, osaka))
        val r = repo(api, store)
        r.acquire()
        runCurrent()
        assertTrue(api.calls.isEmpty())
        assertEquals(store.last, r.state.value)
        advanceTimeBy(10 * min + 1)
        assertEquals(1, api.calls.size)
    }

    @Test fun staleCacheIsRefetchedAtStart() = runTest {
        advanceTimeBy(100 * min)
        val api = FakeApi(this)
        val r = repo(api, FakeStore(weather(testScheduler.currentTime - 20 * min, osaka)))
        r.acquire()
        runCurrent()
        assertEquals(1, api.calls.size)
    }

    @Test fun retriesAfter30s2mAnd5mThenWaitsAFullInterval() = runTest {
        val api = FakeApi(this).apply { failuresLeft = 10 }
        val r = repo(api)
        r.acquire()
        runCurrent()
        advanceTimeBy(30_000); runCurrent()
        advanceTimeBy(120_000); runCurrent()
        advanceTimeBy(300_000); runCurrent()
        val times = api.calls.map { it.first }
        assertEquals(listOf(0L, 30_000L, 150_000L, 450_000L), times)
        assertEquals("offline", r.status.value.lastError)
        assertNull(r.state.value)
        // No hammering after the retries are exhausted …
        advanceTimeBy(14 * min)
        assertEquals(4, api.calls.size)
        // … the next attempt comes a full interval later.
        advanceTimeBy(2 * min)
        assertEquals(5, api.calls.size)
        assertEquals(5, r.log.value.size)
        assertFalse(r.log.value.first().ok)
    }

    @Test fun movingMoreThan10kmTriggersAFetch() = runTest {
        val api = FakeApi(this)
        val loc = MutableStateFlow<WeatherLocation?>(WeatherLocation(osaka, LocationSource.DEVICE))
        val r = repo(api, location = loc)
        r.acquire()
        runCurrent()
        loc.value = WeatherLocation(Coordinates(34.70, 135.50), LocationSource.DEVICE) // ~6 km
        advanceTimeBy(2 * min)
        assertEquals(1, api.calls.size)
        loc.value = WeatherLocation(kyoto, LocationSource.DEVICE)
        runCurrent()
        assertEquals(2, api.calls.size)
        assertEquals(kyoto, api.calls.last().second)
    }

    @Test fun tapRefreshesImmediately() = runTest {
        val api = FakeApi(this)
        val r = repo(api)
        r.acquire()
        runCurrent()
        advanceTimeBy(1 * min)
        r.refresh()
        runCurrent()
        assertEquals(2, api.calls.size)
    }

    @Test fun twoHoldersKeepPollingUntilBothRelease() = runTest {
        val api = FakeApi(this)
        val r = repo(api)
        val car = r.acquire()
        val phone = r.acquire()
        runCurrent()
        car()
        car() // double release is harmless
        advanceTimeBy(16 * min)
        assertEquals(2, api.calls.size)
        phone()
        advanceTimeBy(30 * min)
        assertEquals(2, api.calls.size)
    }
}
