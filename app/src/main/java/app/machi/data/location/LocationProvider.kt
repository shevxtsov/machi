package app.machi.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import app.machi.data.weather.Coordinates
import app.machi.data.weather.LocationSource
import app.machi.data.weather.WeatherLocation
import app.machi.settings.WeatherSource
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Approximate device position from the Fused Location Provider (coarse permission only).
 *
 * Emits the last known position first (or null when there is none or no permission), then
 * updates roughly every 10 minutes; positions closer than 5 km to the previous one are dropped.
 * The flow is cold: location updates run only while weather is being polled.
 */
class LocationProvider(private val context: Context) {

    private val client by lazy { LocationServices.getFusedLocationProviderClient(context) }

    private val _permissionVersion = MutableStateFlow(0)

    /** Bumped when the permission may have changed, so open location flows restart. */
    val permissionVersion: StateFlow<Int> = _permissionVersion.asStateFlow()

    fun onPermissionMaybeChanged() = _permissionVersion.update { it + 1 }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // checked in hasPermission()
    fun positions(): Flow<Coordinates?> = callbackFlow {
        if (!hasPermission()) {
            trySend(null)
            awaitClose { }
            return@callbackFlow
        }
        var last: Coordinates? = null
        fun offer(location: Location?) {
            val c = location?.let { Coordinates(it.latitude, it.longitude) } ?: return
            val prev = last
            if (prev == null || prev.distanceKm(c) >= MIN_MOVE_KM) {
                last = c
                trySend(c)
            }
        }
        // No cached fix (fresh boot, emulator): ask for one now instead of waiting for the
        // first periodic update 10 minutes later. Give up after a few seconds → scene city.
        val currentToken = CancellationTokenSource()
        fun requestCurrent() {
            val req = CurrentLocationRequest.Builder()
                .setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
                .setMaxUpdateAgeMillis(INTERVAL_MS)
                .setDurationMillis(CURRENT_FIX_TIMEOUT_MS)
                .build()
            client.getCurrentLocation(req, currentToken.token)
                .addOnSuccessListener { loc -> if (loc != null) offer(loc) else if (last == null) trySend(null) }
                .addOnFailureListener { e ->
                    Log.w(TAG, "getCurrentLocation failed", e)
                    if (last == null) trySend(null)
                }
        }
        client.lastLocation
            .addOnSuccessListener { loc -> if (loc != null) offer(loc) else requestCurrent() }
            .addOnFailureListener { e ->
                Log.w(TAG, "lastLocation failed", e)
                requestCurrent()
            }
        val request = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, INTERVAL_MS)
            .setMinUpdateIntervalMillis(MIN_INTERVAL_MS)
            .build()
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) = offer(result.lastLocation)
        }
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
        awaitClose {
            currentToken.cancel()
            client.removeLocationUpdates(callback)
        }
    }

    companion object {
        private const val TAG = "LocationProvider"
        const val INTERVAL_MS = 10 * 60 * 1000L
        const val MIN_INTERVAL_MS = 60 * 1000L
        const val MIN_MOVE_KM = 5.0
        const val CURRENT_FIX_TIMEOUT_MS = 10_000L
    }
}

/**
 * Resolves where to ask for weather: the device position ("здесь") or the scene city.
 * Without a device position (no permission yet, no fix) it falls back to the scene city and
 * says so, so diagnostics can show it. The scene city comes from city.json of the chosen city.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun weatherLocations(
    source: Flow<WeatherSource>,
    devicePositions: () -> Flow<Coordinates?>,
    sceneCity: Flow<Coordinates>,
    restart: Flow<Int> = flowOf(0),
): Flow<WeatherLocation> = combine(source.distinctUntilChanged(), restart) { s, _ -> s }.flatMapLatest { s ->
    when (s) {
        WeatherSource.SCENE_CITY -> sceneCity.map { WeatherLocation(it, LocationSource.SCENE_CITY) }
        WeatherSource.HERE -> combine(devicePositions(), sceneCity) { c, city ->
            if (c != null) WeatherLocation(c, LocationSource.DEVICE)
            else WeatherLocation(city, LocationSource.SCENE_CITY_FALLBACK)
        }
    }
}.distinctUntilChanged()

/** Same, for a fixed scene city. */
fun weatherLocations(
    source: Flow<WeatherSource>,
    devicePositions: () -> Flow<Coordinates?>,
    sceneCity: Coordinates,
    restart: Flow<Int> = flowOf(0),
): Flow<WeatherLocation> = weatherLocations(source, devicePositions, flowOf(sceneCity), restart)
