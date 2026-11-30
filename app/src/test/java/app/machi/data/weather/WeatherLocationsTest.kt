package app.machi.data.weather

import app.machi.data.location.weatherLocations
import app.machi.settings.WeatherSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherLocationsTest {

    private val city = Coordinates(34.652, 135.506)
    private val kyoto = Coordinates(35.011, 135.768)

    @Test fun deviceFallbackAndCity() = runTest {
        val source = MutableStateFlow(WeatherSource.HERE)
        val device = MutableStateFlow<Coordinates?>(null)
        val seen = mutableListOf<WeatherLocation>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            weatherLocations(source, { device }, city).toList(seen)
        }
        device.value = kyoto
        source.value = WeatherSource.SCENE_CITY
        source.value = WeatherSource.HERE
        assertEquals(
            listOf(
                WeatherLocation(city, LocationSource.SCENE_CITY_FALLBACK), // no fix yet / no permission
                WeatherLocation(kyoto, LocationSource.DEVICE),
                WeatherLocation(city, LocationSource.SCENE_CITY),
                WeatherLocation(kyoto, LocationSource.DEVICE),
            ),
            seen,
        )
    }

    @Test fun permissionChangeRestartsTheDeviceFlow() = runTest {
        val restart = MutableStateFlow(0)
        var subscriptions = 0
        val seen = mutableListOf<WeatherLocation>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            weatherLocations(
                MutableStateFlow(WeatherSource.HERE),
                { subscriptions++; MutableStateFlow(if (subscriptions > 1) kyoto else null) },
                city,
                restart,
            ).toList(seen)
        }
        restart.value = 1
        assertEquals(2, subscriptions)
        assertEquals(LocationSource.DEVICE, seen.last().source)
    }
}
