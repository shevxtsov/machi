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

    override fun post(callback: (Long) -> Unit) {
        val cb = Choreographer.FrameCallback { t ->
            pending = null
            callback(t)
        }
        pending = cb
        choreographer.postFrameCallback(cb)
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
 * The ANIMATED mode (30 fps while parked) arrives in milestone M5.
 */
class FrameScheduler(
    private val clock: FrameClock,
    /** Draws one frame. Returns true when nothing more needs drawing. */
    private val draw: (frameTimeNanos: Long) -> Boolean,
) {
    private var posted = false
    private var dirty = false
    private var paused = false

    val isPaused: Boolean get() = paused

    fun requestFrame() {
        dirty = true
        schedule()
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
        if (dirty) schedule()
    }

    fun stop() {
        pause()
        dirty = false
    }

    private fun schedule() {
        if (paused || posted) return
        posted = true
        clock.post(::onVsync)
    }

    private fun onVsync(frameTimeNanos: Long) {
        posted = false
        if (paused) return
        dirty = false
        val done = draw(frameTimeNanos)
        if (!done) requestFrame()
    }
}
