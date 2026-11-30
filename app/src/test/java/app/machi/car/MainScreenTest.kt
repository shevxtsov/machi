package app.machi.car

import android.os.Looper
import androidx.car.app.OnDoneCallback
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestCarContext
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.machi.data.car.CarDataSource
import app.machi.data.car.CarField
import app.machi.data.car.CarSnapshot
import app.machi.data.car.FieldStatus
import app.machi.data.car.MotionState
import app.machi.data.weather.Coordinates
import app.machi.data.weather.WeatherState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class MainScreenTest {

    private val carContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())

    private class FakeCar : CarDataSource {
        override val snapshot = MutableStateFlow(CarSnapshot())
        override val motion = MutableStateFlow(MotionState.UNKNOWN)
        var holders = 0
        override fun acquire() { holders++ }
        override fun release() { holders-- }
    }

    private val car = FakeCar()
    private val weather = MutableStateFlow<WeatherState?>(null)
    private var refreshes = 0

    private fun screen() = MainScreen(
        carContext, "Осака · Синсэкай", car, weather,
        onRefreshWeather = { refreshes++ },
        settingsScreen = { error("not used") },
        wallClock = { 1_000_000L },
    )

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun grid(controller: ScreenController): GridTemplate =
        (controller.screen.onGetTemplate() as MapWithContentTemplate).contentTemplate as GridTemplate

    private fun titles(g: GridTemplate) = g.singleList!!.items.map { (it as GridItem).title.toString() }
    private fun texts(g: GridTemplate) = g.singleList!!.items.map { (it as GridItem).text.toString() }

    private fun <T> ok(v: T) = CarField(v, FieldStatus.SUCCESS, 1L)
    private fun <T> st(s: FieldStatus) = CarField<T>(null, s, 1L)

    @Test
    fun loadingUntilStatusesArriveOrThreeSeconds() {
        val c = ScreenController(screen()).moveToState(Lifecycle.State.RESUMED)
        idle(10)
        val g = grid(c)
        assertTrue(g.isLoading)
        assertEquals("Осака · Синсэкай", g.header?.title.toString())
        assertEquals("subscribes to CarInfo on start", 1, car.holders)

        idle(3_100)
        assertEquals(listOf("Скорость", "Топливо", "Запас хода", "Пробег", "Погода"), titles(grid(c)))
        assertEquals(List(5) { "—" }, texts(grid(c)))

        c.moveToState(Lifecycle.State.CREATED)
        assertEquals("unsubscribes on stop", 0, car.holders)
    }

    @Test
    fun cardSetIsFixedAfterFirstStatusesAndUnimplementedIsDropped() {
        val c = ScreenController(screen()).moveToState(Lifecycle.State.RESUMED)
        car.snapshot.value = CarSnapshot(
            rawSpeedMps = ok(20f), displaySpeedMps = st(FieldStatus.UNIMPLEMENTED),
            fuelPercent = ok(48f), rangeRemainingMeters = st(FieldStatus.UNIMPLEMENTED),
            odometerMeters = st(FieldStatus.UNAVAILABLE),
        )
        idle(10)
        assertEquals(listOf("Скорость", "Топливо", "Пробег", "Погода"), titles(grid(c)))
        assertEquals("72 км/ч", texts(grid(c))[0])
        assertEquals("—", texts(grid(c))[2])

        // Later the range starts arriving: the set does NOT change within the session.
        car.snapshot.value = car.snapshot.value.copy(rangeRemainingMeters = ok(400_000f))
        idle(1_100)
        assertEquals(4, grid(c).singleList!!.items.size)
    }

    @Test
    fun updatesKeepTitlesAndAreThrottledToOncePerSecond() {
        val c = ScreenController(screen()).moveToState(Lifecycle.State.RESUMED)
        car.snapshot.value = CarSnapshot(rawSpeedMps = ok(0f), fuelPercent = ok(50f), odometerMeters = ok(1_000_000f))
        idle(10)
        c.reset()
        val firstTitles = titles(grid(c))

        // 20 speed changes within ~1 s → at most 2 invalidates.
        repeat(20) { i ->
            car.snapshot.value = car.snapshot.value.copy(rawSpeedMps = ok(i.toFloat()))
            idle(50)
        }
        idle(1_100)
        val invalidations = c.templatesReturned.size
        assertTrue("invalidations=$invalidations", invalidations in 1..2)
        assertEquals(firstTitles, titles(grid(c)))
        assertEquals("68 км/ч", texts(grid(c))[0])

        // No visible change → no invalidate.
        c.reset()
        car.snapshot.value = car.snapshot.value.copy(rawSpeedMps = CarField(19.0001f, FieldStatus.SUCCESS, 99L))
        idle(1_500)
        assertEquals(0, c.templatesReturned.size)
    }

    @Test
    fun weatherCardShowsWeatherAndTapRefreshes() {
        val c = ScreenController(screen()).moveToState(Lifecycle.State.RESUMED)
        weather.value = WeatherState(
            -7.0, -10.0, 73, true, 90, 0.0, 0.0, 0.0, 0.3, 5.0, null, null,
            fetchedAtEpochMs = 1_000_000L - 60_000L, coordinates = Coordinates(34.65, 135.51), timezone = "Asia/Tokyo",
        )
        idle(3_100)
        val g = grid(c)
        val weatherItem = g.singleList!!.items.last() as GridItem
        assertEquals("−7° · снег", weatherItem.text.toString())
        weatherItem.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        idle(10)
        assertEquals(1, refreshes)
    }
}
