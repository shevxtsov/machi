package app.machi.debug

import app.machi.render.CameraSetup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * The debug camera (debug builds only): a pose per city, set by gestures in the phone preview.
 * Kept in memory for the life of the process and shared by the phone and Android Auto, so DHU
 * shows the same view while it is being tuned; a restart brings every city back to its
 * city.json camera, so a forgotten override never sticks. In release ([enabled] = false) it
 * holds nothing.
 */
class DebugCamera(private val enabled: Boolean) {
    private val _poses = MutableStateFlow<Map<String, CameraSetup>>(emptyMap())
    val poses: StateFlow<Map<String, CameraSetup>> = _poses.asStateFlow()

    /** The override for [cityId], or null for the city's own camera. */
    fun pose(cityId: String): Flow<CameraSetup?> = poses.map { it[cityId] }.distinctUntilChanged()

    fun set(cityId: String, setup: CameraSetup) {
        if (!enabled) return
        _poses.value = _poses.value + (cityId to setup.clamped())
    }

    fun reset(cityId: String) {
        _poses.value = _poses.value - cityId
    }
}

/**
 * What the preview's gestures do to the camera (pure). Pixels are those of the preview surface;
 * [viewHeightPx] and the camera's angle make one finger move the view by as much as it moves
 * on the glass, whatever the screen.
 *
 * - one finger: look around — sideways turns the heading, up and down tilts;
 * - two fingers: walk — the scene follows the fingers (drag down = step forward, sideways = step aside);
 * - pinch: zoom (narrower or wider angle);
 * - height: buttons, in [HEIGHT_STEP] steps.
 */
object CameraMoves {
    const val HEIGHT_STEP = 0.5

    /** Degrees of view per pixel of the surface's height. */
    private fun degreesPerPixel(s: CameraSetup, viewHeightPx: Int) = s.fovDeg / viewHeightPx.coerceAtLeast(1)

    /** Grab-the-scene look: dragging right turns the camera left, dragging down tilts it up. */
    fun look(s: CameraSetup, dxPx: Float, dyPx: Float, viewHeightPx: Int): CameraSetup {
        val k = degreesPerPixel(s, viewHeightPx)
        return s.copy(yawDeg = s.yawDeg - dxPx * k, pitchDeg = s.pitchDeg - dyPx * k).clamped()
    }

    /**
     * Two-finger walk over the ground. A pixel is worth what it covers at the focus distance,
     * so the subject moves with the fingers.
     */
    fun walk(s: CameraSetup, dxPx: Float, dyPx: Float, viewHeightPx: Int): CameraSetup {
        val focus = if (s.focusM > 0) s.focusM else app.machi.render.CameraRig.DEFAULT_FOCUS
        val metresPerPixel = 2.0 * focus * tan(Math.toRadians(s.fovDeg) / 2.0) / viewHeightPx.coerceAtLeast(1)
        val yaw = Math.toRadians(s.yawDeg)
        // Ground directions: forward (heading) and right.
        val fx = sin(yaw)
        val fz = -cos(yaw)
        val rx = cos(yaw)
        val rz = sin(yaw)
        val forward = dyPx * metresPerPixel
        val aside = -dxPx * metresPerPixel
        return s.copy(x = s.x + fx * forward + rx * aside, z = s.z + fz * forward + rz * aside).clamped()
    }

    /** Pinch: spreading the fingers ([scale] > 1) narrows the angle by the same factor. */
    fun zoom(s: CameraSetup, scale: Float): CameraSetup {
        if (scale <= 0f) return s
        val t = tan(Math.toRadians(s.fovDeg) / 2.0) / scale
        return s.copy(fovDeg = Math.toDegrees(2.0 * atan(t))).clamped()
    }

    fun raise(s: CameraSetup, steps: Int): CameraSetup = s.copy(heightM = s.heightM + steps * HEIGHT_STEP).clamped()
}
