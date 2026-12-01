package app.machi.data.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        kmh(50f, 0)
        assertEquals(3_000L, d.nextDeadline()) // a moving sample expires after 3 s
        kmh(0f, 1_000)
        assertEquals(6_000L, d.nextDeadline()) // the stop comes before the trusted stop sample expires
        kmh(0f, 3_500) // a second stop sample: the host streams, strict 3 s from now on
        assertEquals(6_000L, d.nextDeadline())
        kmh(0f, 6_000)
        assertEquals(9_000L, d.nextDeadline())
    }

    // ---- OPEN_QUESTIONS №11 (M5): hosts that send the speed only when it changes ----

    @Test fun loneStopSampleFromAnOnChangeHostStaysValid() {
        kmh(30f, 0)
        kmh(0f, 1_000) // DHU "speed 0": one sample, then silence
        assertEquals(SpeedDelivery.ON_CHANGE, d.delivery)
        assertEquals(MotionState.MOVING, d.evaluate(5_999))
        assertEquals(MotionState.STOPPED, d.evaluate(6_000))
        assertEquals(MotionState.STOPPED, d.evaluate(60_000))
        assertTrue(d.trustingOldStop(60_000))
        assertEquals(59_000L, d.sampleAgeMs(60_000))
    }

    @Test fun trustedStopSampleExpiresAfterTenMinutes() {
        kmh(0f, 0)
        assertEquals(MotionState.STOPPED, d.evaluate(5_000))
        assertEquals(600_000L, d.nextDeadline())
        assertEquals(MotionState.STOPPED, d.evaluate(599_999))
        assertEquals(MotionState.UNKNOWN, d.evaluate(600_000))
    }

    @Test fun anyFastSampleStopsAtOnceEvenAfterALongStop() {
        kmh(0f, 0)
        assertEquals(MotionState.STOPPED, d.evaluate(120_000))
        assertEquals("DHU speed 10 (36 km/h)", MotionState.MOVING, d.onSpeed(CarField(10f, FieldStatus.SUCCESS, 120_500), 120_500))
    }

    @Test fun streamingHostKeepsTheStrictAgeRule() {
        kmh(0f, 0)
        kmh(0f, 1_000)
        assertEquals(SpeedDelivery.STREAM, d.delivery)
        kmh(0f, 5_000)
        assertEquals(MotionState.STOPPED, d.state)
        assertFalse(d.trustingOldStop(7_999))
        assertEquals("the stream stopped: no data = moving", MotionState.UNKNOWN, d.evaluate(8_000))
        // Streaming is remembered for the session: a later lone stop sample is not trusted either.
        kmh(20f, 10_000)
        kmh(0f, 11_000)
        assertEquals(MotionState.UNKNOWN, d.evaluate(14_000))
    }

    @Test fun replayedSampleIsNotStreaming() {
        // Re-subscribing replays the last value with its old timestamp.
        kmh(0f, 1_000)
        d.onSpeed(CarField(0f, FieldStatus.SUCCESS, 1_000), 20_000)
        assertEquals(SpeedDelivery.ON_CHANGE, d.delivery)
        assertEquals(MotionState.STOPPED, d.state)
    }

    @Test fun statusOtherThanSuccessIsUnknownEvenForATrustedStop() {
        kmh(0f, 0)
        assertEquals(MotionState.STOPPED, d.evaluate(10_000))
        assertEquals(MotionState.UNKNOWN, d.onSpeed(CarField(null, FieldStatus.UNAVAILABLE, 10_100), 10_100))
    }

    @Test fun resetForgetsEverything() {
        kmh(0f, 0)
        d.evaluate(6_000)
        d.reset()
        assertEquals(MotionState.UNKNOWN, d.state)
        assertNull(d.nextDeadline())
        assertEquals(SpeedDelivery.NONE, d.delivery)
    }
}
