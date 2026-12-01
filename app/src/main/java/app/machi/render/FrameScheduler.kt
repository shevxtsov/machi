package app.machi.render

import android.view.Choreographer

/** Source of vsync callbacks. Abstracted so the scheduler can be unit-tested without Android. */
interface FrameClock {
    fun post(callback: (frameTimeNanos: Long) -> Unit)
    fun cancel()
}

class ChoreographerFrameClock : FrameClock {
    private val choreographer = Choreographer.getInstance()
    private var pending: Choreographer.FrameCallback? = null
    private var target: ((Long) -> Unit)? = null

    /** One reusable callback: the animation loop posts it every vsync without allocating. */
    private val frameCallback = Choreographer.FrameCallback { t ->
        pending = null
        target?.invoke(t)
    }

    override fun post(callback: (Long) -> Unit) {
        target = callback
        pending = frameCallback
        choreographer.postFrameCallback(frameCallback)
    }

    override fun cancel() {
        pending?.let { choreographer.removeFrameCallback(it) }
        pending = null
    }
}

/**
 * Decides when a frame is drawn.
 *
 * ON_DEMAND (default, and always while driving): a frame is drawn only after [requestFrame];
 * requests coalesce into one vsync. If [draw] returns false (Filament skipped the frame, or
 * assets are still streaming in), the frame is retried on the next vsync.
 * Between events nothing is scheduled at all, so the GPU stays idle.
 *
 * ANIMATED (parked, M5): a steady loop on Choreographer at [fps] — 30 fps is every second vsync
 * on a 60 Hz display, 20 fps every third. Frames sit on a fixed [fps] grid checked against the
 * measured vsync period, so a 90 or 120 Hz display still gets 30 fps, never more, and a vsync
 * delivered late (busy main thread) does not shift the following frames. [setOnDemand] leaves
 * the loop at once: the next vsync draws one last (static) frame and nothing after it.
 */
class FrameScheduler(
    private val clock: FrameClock,
    /** Draws one frame. Returns true when nothing more needs drawing. */
    private val draw: (frameTimeNanos: Long) -> Boolean,
) {
    private var posted = false
    private var dirty = false
    private var paused = false

    var mode: FrameMode = FrameMode.ON_DEMAND
        private set

    /** Target rate while ANIMATED. */
    var fps: Int = 0
        private set

    /** Measured vsync period (shortest gap between consecutive callbacks), ns. */
    var vsyncPeriodNanos: Long = DEFAULT_VSYNC_NANOS
        private set

    /** Vsync callbacks seen while animated (diagnostics: how steady the display clock is). */
    var animatedVsyncs: Long = 0L
        private set

    private var lastVsyncNanos = 0L

    /** Next slot on the [fps] grid; 0 = draw on the next vsync. */
    private var nextDueNanos = 0L
    private var retry = false

    val isPaused: Boolean get() = paused

    private val onVsyncCallback: (Long) -> Unit = ::onVsync

    fun requestFrame() {
        dirty = true
        schedule()
    }

    /** Steady loop at [fps] (30, or 20 when warm). Calling it again only changes the rate. */
    fun setAnimated(fps: Int) {
        require(fps > 0)
        this.fps = fps
        if (mode == FrameMode.ANIMATED) return
        mode = FrameMode.ANIMATED
        nextDueNanos = 0L
        lastVsyncNanos = 0L
        schedule()
    }

    /** Back to one frame per event; one final frame is drawn on the next vsync. */
    fun setOnDemand() {
        if (mode == FrameMode.ON_DEMAND) return
        mode = FrameMode.ON_DEMAND
        fps = 0
        retry = false
        requestFrame()
    }

    /** Screen not visible: stop drawing, but remember that a frame is owed. */
    fun pause() {
        paused = true
        if (posted) {
            clock.cancel()
            posted = false
        }
    }

    fun resume() {
        if (!paused) return
        paused = false
        if (dirty || mode == FrameMode.ANIMATED) schedule()
    }

    fun stop() {
        pause()
        dirty = false
        mode = FrameMode.ON_DEMAND
        fps = 0
    }

    private fun schedule() {
        if (paused || posted) return
        posted = true
        clock.post(onVsyncCallback)
    }

    private fun onVsync(frameTimeNanos: Long) {
        posted = false
        if (paused) return
        if (mode == FrameMode.ANIMATED) {
            onAnimatedVsync(frameTimeNanos)
            return
        }
        dirty = false
        val done = draw(frameTimeNanos)
        if (!done) requestFrame()
    }

    private fun onAnimatedVsync(t: Long) {
        animatedVsyncs++
        if (lastVsyncNanos != 0L) {
            val gap = t - lastVsyncNanos
            if (gap in MIN_VSYNC_NANOS..MAX_VSYNC_NANOS && gap < vsyncPeriodNanos) vsyncPeriodNanos = gap
        }
        lastVsyncNanos = t
        val interval = 1_000_000_000L / fps
        val due = nextDueNanos == 0L || retry || t >= nextDueNanos - vsyncPeriodNanos / 2
        if (due) {
            dirty = false
            retry = false
            val done = draw(t)
            if (done) {
                // Frames stay on a fixed grid: a late vsync does not push the next frame back, so a
                // busy main thread costs no rate, and the grid never allows more than [fps] on average.
                // More than one slot behind: start a new grid instead of catching up with a burst.
                nextDueNanos = if (nextDueNanos == 0L || t - nextDueNanos > interval) t + interval else nextDueNanos + interval
            } else {
                retry = true
            }
        }
        // draw() may have switched the mode back (e.g. a speed callback during the frame).
        if (mode == FrameMode.ANIMATED) schedule() else if (dirty) schedule()
    }

    private companion object {
        const val DEFAULT_VSYNC_NANOS = 16_666_667L
        const val MIN_VSYNC_NANOS = 4_000_000L
        const val MAX_VSYNC_NANOS = 50_000_000L
    }
}
