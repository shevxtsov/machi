package app.machi.car

import android.os.SystemClock
import androidx.car.app.Screen
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Glue between [RefreshThrottle] and a Screen: content goes in, invalidate() comes out
 * no more than once a second and only when something visible changed.
 */
class ScreenRefresher<T>(
    private val screen: Screen,
    private val uptime: () -> Long = SystemClock::uptimeMillis,
) {
    private val throttle = RefreshThrottle<T>()
    private var job: Job? = null

    /** What onGetTemplate should render; null until the first content arrives. */
    val shown: T? get() = throttle.shown

    /** What the screen shows before anything was submitted (no invalidate for it). */
    fun seed(content: T) = throttle.seed(content)

    fun submit(content: T) {
        val wait = throttle.submit(content, uptime()) ?: return
        if (job?.isActive == true) return // the pending flush will pick up the newest content
        job = screen.lifecycleScope.launch {
            delay(wait)
            if (throttle.flush(uptime())) screen.invalidate()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}
