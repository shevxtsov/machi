package app.machi.render

import app.machi.data.car.CarField
import app.machi.data.car.FieldStatus
import app.machi.data.car.MotionDetector
import app.machi.data.car.MotionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationPolicyTest {

    private val policy = AnimationPolicy()

    private fun input(
        motion: MotionState = MotionState.STOPPED,
        setting: Boolean = true,
        thermal: ThermalLevel = ThermalLevel.NORMAL,
        visible: Boolean = true,
        weather: Any? = "rain",
    ) = PolicyInput(motion, setting, thermal, visible, weather)

    @Test fun animatesAt30FpsWhenParkedAndAllowed() {
        val d = policy.update(input(), 0)
        assertEquals(FrameMode.ANIMATED, d.mode)
        assertEquals(30, d.fps)
        assertNull(d.reason)
    }

    @Test fun movingAndUnknownAreStaticAtOnce() {
        policy.update(input(), 0)
        val moving = policy.update(input(MotionState.MOVING), 1_000)
        assertEquals(FrameMode.ON_DEMAND, moving.mode)
        assertEquals(StillReason.MOVING, moving.reason)
        assertEquals(0, moving.fps)
        policy.update(input(), 2_000)
        val unknown = policy.update(input(MotionState.UNKNOWN), 2_001)
        assertEquals(FrameMode.ON_DEMAND, unknown.mode)
        assertEquals(StillReason.NO_SPEED, unknown.reason)
    }

    @Test fun startsWithoutSpeedData() {
        assertEquals(StillReason.NO_SPEED, policy.decision.reason)
        assertEquals(FrameMode.ON_DEMAND, policy.update(input(MotionState.UNKNOWN), 0).mode)
    }

    @Test fun settingOffMeansNoAnimation() {
        val d = policy.update(input(setting = false), 0)
        assertEquals(FrameMode.ON_DEMAND, d.mode)
        assertEquals(StillReason.SETTING_OFF, d.reason)
        assertEquals(FrameMode.ANIMATED, policy.update(input(setting = true), 10).mode)
    }

    @Test fun thermalLevels() {
        assertEquals(20, policy.update(input(thermal = ThermalLevel.WARM), 0).fps)
        assertEquals(StillReason.HOT, policy.update(input(thermal = ThermalLevel.HOT), 1).reason)
        assertEquals(StillReason.BATTERY, policy.update(input(thermal = ThermalLevel.BATTERY), 2).reason)
        assertEquals(30, policy.update(input(), 3).fps)
    }

    @Test fun invisibleScreenDoesNotAnimate() {
        assertEquals(StillReason.NOT_VISIBLE, policy.update(input(visible = false), 0).reason)
    }

    @Test fun motionOutranksEveryOtherReason() {
        val d = policy.update(input(MotionState.MOVING, setting = false, thermal = ThermalLevel.HOT, visible = false), 0)
        assertEquals(StillReason.MOVING, d.reason)
    }

    @Test fun pausesAfterTenMinutesUntilTheNextStop() {
        val min = 60_000L
        policy.update(input(), 0)
        assertEquals(10 * min, policy.nextDeadline())
        assertEquals(FrameMode.ANIMATED, policy.update(input(), 10 * min - 1).mode)
        val paused = policy.update(input(), 10 * min)
        assertEquals(StillReason.TIME_LIMIT, paused.reason)
        assertNull(policy.nextDeadline())
        assertEquals(StillReason.TIME_LIMIT, policy.update(input(), 30 * min).reason)
        // Drive off and stop again: a new stop, a new 10 minutes.
        policy.update(input(MotionState.MOVING), 31 * min)
        assertEquals(FrameMode.ANIMATED, policy.update(input(), 32 * min).mode)
        assertEquals(FrameMode.ANIMATED, policy.update(input(), 41 * min).mode)
        assertEquals(StillReason.TIME_LIMIT, policy.update(input(), 42 * min).reason)
    }

    @Test fun weatherChangeEndsThePause() {
        val min = 60_000L
        policy.update(input(weather = "rain"), 0)
        assertEquals(StillReason.TIME_LIMIT, policy.update(input(weather = "rain"), 10 * min).reason)
        assertEquals(FrameMode.ANIMATED, policy.update(input(weather = "snow"), 11 * min).mode)
        assertEquals(21 * min, policy.nextDeadline())
    }

    @Test fun hidingTheScreenDoesNotRestartTheTenMinutes() {
        val min = 60_000L
        policy.update(input(), 0)
        policy.update(input(visible = false), 6 * min) // 6 min animated
        policy.update(input(visible = true), 20 * min)
        assertEquals(24 * min, policy.nextDeadline())
        assertEquals(StillReason.TIME_LIMIT, policy.update(input(), 24 * min).reason)
    }

    @Test fun animationStartsOnlyFiveSecondsAfterTheCarStops() {
        // MotionDetector + policy together, as in the car: speed 0 from t = 0.
        val detector = MotionDetector()
        fun speed(mps: Float, at: Long) = policy.update(input(detector.onSpeed(CarField(mps, FieldStatus.SUCCESS, at), at)), at)
        fun tick(at: Long) = policy.update(input(detector.evaluate(at)), at)
        speed(13.4f, 0)
        for (t in 1_000L..4_000L step 1_000L) assertEquals(FrameMode.ON_DEMAND, speed(0f, t).mode)
        assertEquals(FrameMode.ON_DEMAND, tick(5_999).mode)
        assertEquals(FrameMode.ANIMATED, speed(0f, 6_000).mode)
        // DHU "speed 10": back to static frames in the same call.
        val d = speed(10f, 6_500)
        assertEquals(FrameMode.ON_DEMAND, d.mode)
        assertEquals(StillReason.MOVING, d.reason)
    }

    @Test fun noSpeedDataNeverAnimates() {
        val detector = MotionDetector()
        for (t in 0L..60_000L step 5_000L) {
            assertFalse(policy.update(input(detector.evaluate(t)), t).animated)
        }
        assertTrue(policy.decision.reason == StillReason.NO_SPEED)
    }
}
