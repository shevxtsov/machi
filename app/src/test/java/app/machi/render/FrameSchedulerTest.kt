package app.machi.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSchedulerTest {

    private class FakeClock : FrameClock {
        val pending = ArrayDeque<(Long) -> Unit>()
        var time = 0L
        override fun post(callback: (Long) -> Unit) { pending.addLast(callback) }
        override fun cancel() = pending.clear()
        fun vsync() {
            time += 16_666_667
            val cbs = pending.toList()
            pending.clear()
            cbs.forEach { it(time) }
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
}
