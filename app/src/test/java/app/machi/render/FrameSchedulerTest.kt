package app.machi.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSchedulerTest {

    private class FakeClock : FrameClock {
        val pending = ArrayDeque<(Long) -> Unit>()
        var time = 0L
        var period = 16_666_667L
        override fun post(callback: (Long) -> Unit) { pending.addLast(callback) }
        override fun cancel() = pending.clear()
        fun vsync() {
            time += period
            val cbs = pending.toList()
            pending.clear()
            cbs.forEach { it(time) }
        }

        /** Vsyncs for [seconds] of display time. */
        fun run(seconds: Double) = repeat((seconds * 1e9 / period).toInt()) { vsync() }

        /** A vsync the main thread is too busy to deliver: the callback waits for the next one. */
        fun busyVsync() {
            time += period
        }
    }

    private val clock = FakeClock()
    private var draws = 0
    private var results = ArrayDeque<Boolean>()
    private val scheduler = FrameScheduler(clock) {
        draws++
        results.removeFirstOrNull() ?: true
    }

    @Test fun idleSchedulesNothing() {
        clock.vsync()
        assertEquals(0, draws)
        assertTrue(clock.pending.isEmpty())
    }

    @Test fun requestsCoalesceIntoOneFrame() {
        scheduler.requestFrame()
        scheduler.requestFrame()
        scheduler.requestFrame()
        assertEquals(1, clock.pending.size)
        clock.vsync()
        assertEquals(1, draws)
        clock.vsync()
        assertEquals("no further frames without new events", 1, draws)
    }

    @Test fun skippedFrameIsRetriedOnNextVsync() {
        results.addAll(listOf(false, false, true))
        scheduler.requestFrame()
        repeat(5) { clock.vsync() }
        assertEquals(3, draws)
        assertTrue(clock.pending.isEmpty())
    }

    @Test fun pausedSchedulerDrawsOwedFrameOnResume() {
        scheduler.pause()
        scheduler.requestFrame()
        clock.vsync()
        assertEquals(0, draws)
        assertTrue(scheduler.isPaused)
        scheduler.resume()
        clock.vsync()
        assertEquals(1, draws)
        assertFalse(scheduler.isPaused)
    }

    @Test fun pauseCancelsPendingFrame() {
        scheduler.requestFrame()
        scheduler.pause()
        assertTrue(clock.pending.isEmpty())
        clock.vsync()
        assertEquals(0, draws)
    }

    @Test fun requestDuringDrawSchedulesAnotherFrame() {
        var reentered = false
        val s = FrameScheduler(clock) {
            draws++
            if (!reentered) {
                reentered = true
                // e.g. a weather update arriving while a frame is drawn
                schedulerRef?.requestFrame()
            }
            true
        }
        schedulerRef = s
        s.requestFrame()
        clock.vsync()
        clock.vsync()
        assertEquals(2, draws)
    }

    private var schedulerRef: FrameScheduler? = null

    // ---- ANIMATED (M5) ----

    @Test fun animatedDraws30FpsOnEverySecondVsyncAt60Hz() {
        scheduler.setAnimated(30)
        clock.run(1.0)
        assertEquals(30, draws)
        assertEquals(FrameMode.ANIMATED, scheduler.mode)
    }

    @Test fun warmDraws20Fps() {
        scheduler.setAnimated(20)
        clock.run(1.0)
        assertEquals(20, draws)
    }

    @Test fun neverMoreThan30FpsOnFastDisplays() {
        clock.period = 8_333_333L // 120 Hz
        scheduler.setAnimated(30)
        clock.run(2.0)
        assertTrue("draws $draws", draws in 59..61)
        val s = FrameScheduler(clock.also { it.pending.clear(); it.period = 11_111_111L }) { draws++; true } // 90 Hz
        draws = 0
        s.setAnimated(30)
        clock.run(2.0)
        assertTrue("draws $draws", draws in 59..61)
    }

    @Test fun rateChangesWithoutRestartingTheLoop() {
        scheduler.setAnimated(30)
        clock.run(1.0)
        scheduler.setAnimated(20)
        clock.run(1.0)
        assertTrue("draws $draws", draws in 49..51)
    }

    @Test fun leavingAnimatedDrawsOneStaticFrameThenNothing() {
        scheduler.setAnimated(30)
        clock.run(0.5)
        val before = draws
        scheduler.setOnDemand()
        assertEquals(FrameMode.ON_DEMAND, scheduler.mode)
        assertEquals(0, scheduler.fps)
        clock.vsync()
        assertEquals("one final static frame on the very next vsync", before + 1, draws)
        clock.run(2.0)
        assertEquals("idle: 0 frames", before + 1, draws)
        assertTrue(clock.pending.isEmpty())
    }

    @Test fun onDemandStillWorksAfterAnimation() {
        scheduler.setAnimated(30)
        clock.run(0.2)
        scheduler.setOnDemand()
        clock.run(0.5)
        val before = draws
        scheduler.requestFrame()
        clock.run(0.5)
        assertEquals(before + 1, draws)
    }

    @Test fun skippedAnimatedFrameIsRetriedOnTheNextVsync() {
        results.addAll(listOf(true, false))
        scheduler.setAnimated(30)
        clock.vsync() // drawn
        clock.vsync() // not due
        clock.vsync() // due, Filament skips it
        clock.vsync() // retried at once
        assertEquals(3, draws)
    }

    @Test fun pauseStopsTheLoopAndResumeRestartsIt() {
        scheduler.setAnimated(30)
        clock.run(0.5)
        scheduler.pause()
        val before = draws
        clock.run(1.0)
        assertEquals(before, draws)
        scheduler.resume()
        clock.run(1.0)
        assertTrue(draws - before in 29..31)
    }

    @Test fun busyMainThreadDoesNotCostRate() {
        // Every third vsync is lost (main thread busy): 40 callbacks a second, still 30 frames.
        scheduler.setAnimated(30)
        val drawTimes = mutableListOf<Long>()
        val s = FrameScheduler(clock.also { it.pending.clear() }) { drawTimes += clock.time; true }
        s.setAnimated(30)
        repeat(120) { i -> if (i % 3 == 2) clock.busyVsync() else clock.vsync() }
        val perSecond = drawTimes.count { it <= 1_000_000_000L }
        assertTrue("frames in the first second: $perSecond", perSecond in 29..31)
        // Never more than 30 in any second.
        for (start in drawTimes) {
            assertTrue(drawTimes.count { it in start until start + 1_000_000_000L } <= 31)
        }
    }

    @Test fun farBehindStartsANewGridWithoutABurst() {
        val drawTimes = mutableListOf<Long>()
        val s = FrameScheduler(clock) { drawTimes += clock.time; true }
        s.setAnimated(30)
        clock.run(0.2)
        repeat(10) { clock.busyVsync() } // a 170 ms hiccup
        clock.run(0.5)
        val gaps = drawTimes.zipWithNext { a, b -> b - a }
        assertTrue("one frame right after the hiccup, then the grid: $gaps", gaps.count { it < 30_000_000L } <= 1)
    }
}
