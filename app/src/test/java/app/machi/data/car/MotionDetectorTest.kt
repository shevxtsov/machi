package app.machi.data.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionDetectorTest {

    private val d = MotionDetector()

    private fun kmh(v: Float, at: Long) =
        d.onSpeed(CarField(v / 3.6f, FieldStatus.SUCCESS, at), at)

    @Test fun startsUnknown() {
        assertEquals(MotionState.UNKNOWN, d.state)
        assertNull(d.nextDeadline())
    }

    @Test fun movingAboveThreeKmhImmediately() {
        assertEquals(MotionState.MOVING, kmh(3.5f, 1_000))
    }

    @Test fun stoppedOnlyAfterFiveSecondsBelowOneKmh() {
        kmh(50f, 0)
        assertEquals(MotionState.MOVING, kmh(0f, 1_000))
        assertEquals(MotionState.MOVING, kmh(0f, 3_000))
        assertEquals(MotionState.MOVING, kmh(0.5f, 5_900))
        assertEquals(MotionState.STOPPED, kmh(0f, 6_000))
    }

    @Test fun stopTimerRestartsWhenTheCarCreepsForward() {
        kmh(0f, 0)
        kmh(5f, 2_000) // moving again
        kmh(0f, 3_000)
        assertEquals(MotionState.MOVING, kmh(0f, 7_000))
        assertEquals(MotionState.STOPPED, kmh(0f, 8_000))
    }

    @Test fun hysteresisBetweenOneAndThreeKmh() {
        kmh(0f, 0)
        kmh(0f, 2_000)
        kmh(0f, 4_000)
        assertEquals(MotionState.STOPPED, kmh(0f, 5_000))
        assertEquals("2 km/h keeps STOPPED", MotionState.STOPPED, kmh(2f, 6_000))
        assertEquals(MotionState.MOVING, kmh(3.1f, 6_500))
        assertEquals("2 km/h keeps MOVING", MotionState.MOVING, kmh(2f, 7_000))
    }

    @Test fun staleDataMeansUnknown() {
        kmh(0f, 0)
        kmh(0f, 2_000)
        kmh(0f, 5_000)
        assertEquals(MotionState.STOPPED, d.state)
        assertEquals(MotionState.UNKNOWN, d.evaluate(8_000))
    }

    @Test fun nonSuccessStatusMeansUnknown() {
        kmh(60f, 0)
        assertEquals(MotionState.UNKNOWN, d.onSpeed(CarField(null, FieldStatus.UNAVAILABLE, 100), 100))
        assertEquals(MotionState.UNKNOWN, d.onSpeed(CarField(10f, FieldStatus.UNKNOWN, 200), 200))
    }

    @Test fun lowSpeedFromUnknownStaysUnknownUntilStopped() {
        assertEquals(MotionState.UNKNOWN, kmh(0f, 0))
        assertEquals(MotionState.UNKNOWN, kmh(0f, 2_500))
        assertEquals(MotionState.UNKNOWN, kmh(0f, 4_900))
        assertEquals(MotionState.STOPPED, kmh(0f, 5_000))
    }

    @Test fun deadlineCoversStopAndStaleness() {
        kmh(0f, 1_000)
        assertEquals(4_000L, d.nextDeadline()) // stale at 1000 + 3000 comes before stop at 6000
        kmh(0f, 3_500)
        assertEquals(6_000L, d.nextDeadline())
    }
}
