package app.machi.car

import androidx.car.app.hardware.common.CarUnit
import app.machi.data.car.CarField
import app.machi.data.car.CarSnapshot
import app.machi.data.car.FieldStatus
import app.machi.data.weather.Coordinates
import app.machi.data.weather.WeatherState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardsTest {

    private val nb = ' '
    private fun <T> ok(v: T) = CarField(v, FieldStatus.SUCCESS, 1L)
    private fun <T> st(s: FieldStatus) = CarField<T>(null, s, 1L)

    private fun weather(temp: Double, wmo: Int, fetchedAt: Long) = WeatherState(
        temp, temp, wmo, true, 0, 0.0, 0.0, 0.0, 0.0, 0.0, null, null, fetchedAt, Coordinates(0.0, 0.0), "UTC",
    )

    // ---- formatting ------------------------------------------------------------------------

    @Test fun speedPrefersDisplaySpeedAndRoundsToWholeKmh() {
        val s = CarSnapshot(rawSpeedMps = ok(20f), displaySpeedMps = ok(20.1f))
        assertEquals("72${nb}км/ч", CardFormatter.speed(s))
        assertEquals("72${nb}км/ч", CardFormatter.speed(CarSnapshot(rawSpeedMps = ok(20f))))
    }

    @Test fun speedUsesCarUnits() {
        val s = CarSnapshot(rawSpeedMps = ok(26.8224f), speedDisplayUnit = ok(CarUnit.MILES_PER_HOUR))
        assertEquals("60${nb}миль/ч", CardFormatter.speed(s))
    }

    @Test fun unavailableShowsDash() {
        assertEquals("—", CardFormatter.speed(CarSnapshot(rawSpeedMps = st(FieldStatus.UNAVAILABLE))))
        assertEquals("—", CardFormatter.fuel(CarSnapshot()))
    }

    @Test fun fuelRangeOdometer() {
        val s = CarSnapshot(
            fuelPercent = ok(47.6f),
            rangeRemainingMeters = ok(412_400f),
            odometerMeters = ok(23_517_900f),
        )
        assertEquals("48$nb%", CardFormatter.fuel(s))
        assertEquals("410${nb}км", CardFormatter.range(s))
        assertEquals("23${nb}517${nb}км", CardFormatter.odometer(s))
    }

    @Test fun rangeRoundsToFiveKm() {
        assertEquals("415${nb}км", CardFormatter.range(CarSnapshot(rangeRemainingMeters = ok(412_600f))))
        assertEquals("0${nb}км", CardFormatter.range(CarSnapshot(rangeRemainingMeters = ok(2_000f))))
    }

    @Test fun milesWhenTheCarShowsMiles() {
        val s = CarSnapshot(odometerMeters = ok(16_093_440f), mileageDistanceUnit = ok(CarUnit.MILE))
        assertEquals("10${nb}000${nb}миль", CardFormatter.odometer(s))
    }

    @Test fun weatherTextAndAge() {
        val now = 10 * 3_600_000L
        assertEquals("−7° · снег", CardFormatter.weather(weather(-7.2, 73, now - 60_000), now))
        assertEquals("0° · ясно", CardFormatter.weather(weather(-0.4, 0, now), now))
        assertEquals("−7° · 2${nb}ч назад", CardFormatter.weather(weather(-7.0, 73, now - 2 * 3_600_000L - 1), now))
        assertEquals("—", CardFormatter.weather(null, now))
    }

    // ---- card set --------------------------------------------------------------------------

    @Test fun unimplementedRemovesCardUnavailableKeepsIt() {
        val s = CarSnapshot(
            rawSpeedMps = ok(0f), displaySpeedMps = st(FieldStatus.UNIMPLEMENTED),
            fuelPercent = st(FieldStatus.UNAVAILABLE),
            rangeRemainingMeters = st(FieldStatus.UNIMPLEMENTED),
            odometerMeters = st(FieldStatus.UNIMPLEMENTED),
        )
        assertEquals(listOf(CardId.SPEED, CardId.FUEL, CardId.WEATHER), CardSetPolicy.cards(s, 6))
    }

    @Test fun noPermissionLeavesOnlyWeather() {
        val s = CarSnapshot(
            rawSpeedMps = st(FieldStatus.NO_PERMISSION), displaySpeedMps = st(FieldStatus.NO_PERMISSION),
            fuelPercent = st(FieldStatus.NO_PERMISSION), rangeRemainingMeters = st(FieldStatus.NO_PERMISSION),
            odometerMeters = st(FieldStatus.NO_PERMISSION),
        )
        assertEquals(listOf(CardId.WEATHER), CardSetPolicy.cards(s, 6))
    }

    @Test fun pendingFieldsKeepTheirCards() {
        assertEquals(CardId.entries.toList(), CardSetPolicy.cards(CarSnapshot(), 6))
    }

    @Test fun hostLimitKeepsWeather() {
        assertEquals(listOf(CardId.SPEED, CardId.FUEL, CardId.WEATHER), CardSetPolicy.cards(CarSnapshot(), 3))
    }

    @Test fun lowFuelMarksAlert() {
        val s = CarSnapshot(fuelPercent = ok(8f), energyIsLow = ok(true))
        val cards = CardSetPolicy.texts(listOf(CardId.FUEL), { it.name }, s, null, 0)
        assertTrue(cards.single().alert)
    }

    // ---- refresh throttle ------------------------------------------------------------------

    @Test fun throttleAtMostOncePerSecondAndOnlyOnChange() {
        val t = RefreshThrottle<String>()
        assertEquals(0L, t.submit("a", 0))
        assertTrue(t.flush(0))
        assertNull("same content → nothing", t.submit("a", 100))
        assertEquals(700L, t.submit("b", 300))
        assertEquals("newest content wins", 500L, t.submit("c", 500))
        assertTrue(t.flush(1_000))
        assertEquals("c", t.shown)
        assertEquals(0L, t.submit("d", 2_500))
    }

    @Test fun changeAndRevertBeforeFlushIsNoRefresh() {
        val t = RefreshThrottle<String>()
        t.submit("a", 0); t.flush(0)
        t.submit("b", 100)
        assertNull(t.submit("a", 200))
        assertFalse(t.flush(1_000))
    }
}
