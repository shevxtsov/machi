package app.machi.data.weather

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What diagnostics show about the weather pipeline. */
data class WeatherStatus(
    val location: WeatherLocation? = null,
    val inFlight: Boolean = false,
    val lastAttemptAtEpochMs: Long? = null,
    val lastError: String? = null,
    val lastFailureAtEpochMs: Long? = null,
)

/**
 * Application-level weather source shared by Android Auto and the phone preview.
 *
 * It polls only while somebody holds it active ([acquire]): the Android Auto screen is visible
 * or the phone preview is open. When nobody does, nothing runs. The last good response is cached,
 * so without network the app still shows weather, with its age.
 */
class WeatherRepository(
    private val api: WeatherApi,
    private val store: WeatherStore,
    private val locations: Flow<WeatherLocation>,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val schedule: WeatherSchedule = WeatherSchedule(),
    private val retryDelaysMs: List<Long> = listOf(30_000L, 120_000L, 300_000L),
    private val tickMs: Long = 60_000L,
) {
    private val _state = MutableStateFlow<WeatherState?>(null)
    val state: StateFlow<WeatherState?> = _state.asStateFlow()

    private val _status = MutableStateFlow(WeatherStatus())
    val status: StateFlow<WeatherStatus> = _status.asStateFlow()

    private val _log = MutableStateFlow<List<WeatherRequestRecord>>(emptyList())
    val log: StateFlow<List<WeatherRequestRecord>> = _log.asStateFlow()

    private val holders = MutableStateFlow(0)
    private val manualRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val cacheLoaded = CompletableDeferred<Unit>()

    init {
        scope.launch {
            try {
                store.readLast()?.let { cached -> if (_state.value == null) _state.value = cached }
                _log.value = store.readLog()
            } finally {
                cacheLoaded.complete(Unit)
            }
        }
        scope.launch {
            holders.map { it > 0 }.distinctUntilChanged().collectLatest { active ->
                if (active) runWhileActive()
            }
        }
    }

    /** Starts polling until the returned function is called. Calls may overlap (car + phone). */
    fun acquire(): () -> Unit {
        holders.update { it + 1 }
        var released = false
        return {
            if (!released) {
                released = true
                holders.update { it - 1 }
            }
        }
    }

    /** Fetch right now (tap on the weather card). Ignored while nobody holds the repository. */
    fun refresh() {
        manualRefresh.tryEmit(Unit)
    }

    private sealed interface Event {
        data class Location(val location: WeatherLocation) : Event
        data object Manual : Event
        data object Tick : Event
    }

    private suspend fun runWhileActive() = coroutineScope {
        cacheLoaded.await()
        var location: WeatherLocation? = null
        var fetchJob: Job? = null
        val ticks = flow {
            while (true) {
                emit(Event.Tick)
                delay(tickMs)
            }
        }
        merge(
            locations.map { Event.Location(it) },
            manualRefresh.map { Event.Manual },
            ticks,
        ).collect { event ->
            if (event is Event.Location) {
                location = event.location
                _status.update { it.copy(location = event.location) }
            }
            val loc = location ?: return@collect
            val force = event is Event.Manual
            if (fetchJob?.isActive == true) {
                if (!force) return@collect
                fetchJob?.cancel() // a tap skips the pending retry pause
            }
            val due = schedule.isDue(now(), loc.coordinates.rounded(), _state.value, _status.value.lastFailureAtEpochMs)
            if (force || due) fetchJob = launch { fetchWithRetries(loc) }
        }
    }

    private suspend fun fetchWithRetries(location: WeatherLocation) {
        val coordinates = location.coordinates.rounded()
        for (attempt in 0..retryDelaysMs.size) {
            val startedAt = now()
            _status.update { it.copy(inFlight = true, lastAttemptAtEpochMs = startedAt) }
            try {
                val result = api.fetch(coordinates)
                _state.value = result
                _status.update { it.copy(inFlight = false, lastError = null, lastFailureAtEpochMs = null) }
                record(WeatherRequestRecord(startedAt, now() - startedAt, coordinates, ok = true, attempt = attempt))
                store.writeLast(result)
                return
            } catch (e: CancellationException) {
                _status.update { it.copy(inFlight = false) }
                throw e
            } catch (e: Exception) {
                val message = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "Weather request failed (attempt ${attempt + 1}): $message")
                _status.update { it.copy(inFlight = false, lastError = message) }
                record(WeatherRequestRecord(startedAt, now() - startedAt, coordinates, ok = false, error = message, attempt = attempt))
            }
            if (attempt < retryDelaysMs.size) delay(retryDelaysMs[attempt])
        }
        _status.update { it.copy(lastFailureAtEpochMs = now()) }
    }

    private suspend fun record(entry: WeatherRequestRecord) {
        val updated = (listOf(entry) + _log.value).take(LOG_SIZE)
        _log.value = updated
        try {
            store.writeLog(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cannot persist request log", e)
        }
    }

    companion object {
        private const val TAG = "WeatherRepository"
        const val LOG_SIZE = 10
    }
}
