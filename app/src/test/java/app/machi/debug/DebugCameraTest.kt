package app.machi.debug

import app.machi.render.CameraSetup
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

class DebugCameraTest {

    private val start = CameraSetup(x = 100.0, z = 120.0, heightM = 9.5, yawDeg = 0.0, pitchDeg = 2.0, fovDeg = 40.0, focusM = 40.0)

    @Test fun oneFingerLooksAround() {
        // Grab the scene: dragging right by the view's height turns the camera left by its angle.
        val left = CameraMoves.look(start, dxPx = 1000f, dyPx = 0f, viewHeightPx = 1000)
        assertEquals(-40.0, left.yawDeg, 1e-6)
        assertEquals(start.copy(yawDeg = left.yawDeg), left)
        // Dragging down tilts it up.
        val up = CameraMoves.look(start, 0f, 250f, 1000)
        assertEquals(2.0 - 10.0, up.pitchDeg, 1e-6)
    }

    @Test fun twoFingersWalk() {
        // Facing north: drag down = step forward (north, −Z), drag right = step to the left (west).
        val metresPerPixel = 2 * 40.0 * tan(Math.toRadians(20.0)) / 1000
        val fwd = CameraMoves.walk(start, 0f, 100f, 1000)
        assertEquals(100.0, fwd.x, 1e-9)
        assertEquals(120.0 - 100 * metresPerPixel, fwd.z, 1e-9)
        val aside = CameraMoves.walk(start, 100f, 0f, 1000)
        assertEquals(100.0 - 100 * metresPerPixel, aside.x, 1e-9)
        assertEquals(120.0, aside.z, 1e-9)
        // Facing east, forward is +X.
        val east = CameraMoves.walk(start.copy(yawDeg = 90.0), 0f, 100f, 1000)
        assertEquals(100.0 + 100 * metresPerPixel, east.x, 1e-9)
        assertEquals(start.heightM, east.heightM, 0.0)
    }

    @Test fun pinchZoomsAndHeightSteps() {
        val zoomed = CameraMoves.zoom(start, 2f)
        assertEquals(tan(Math.toRadians(20.0)) / 2, tan(Math.toRadians(zoomed.fovDeg / 2)), 1e-9)
        assertEquals(CameraSetup.MAX_FOV, CameraMoves.zoom(start, 0.01f).fovDeg, 0.0)
        assertEquals(start, CameraMoves.zoom(start, 0f))
        assertEquals(10.5, CameraMoves.raise(start, 2).heightM, 1e-9)
        assertEquals(CameraSetup.MIN_HEIGHT, CameraMoves.raise(start, -100).heightM, 0.0)
    }

    @Test fun posesPerCityInDebugOnly() = runBlocking {
        val camera = DebugCamera(enabled = true)
        assertNull(camera.pose("osaka").first())
        camera.set("osaka", start.copy(pitchDeg = 500.0))
        assertEquals(CameraSetup.MAX_PITCH, camera.pose("osaka").first()!!.pitchDeg, 0.0)
        assertNull(camera.pose("kyoto").first())
        camera.reset("osaka")
        assertNull(camera.pose("osaka").first())

        val release = DebugCamera(enabled = false)
        release.set("osaka", start)
        assertTrue(release.poses.value.isEmpty())
    }
}
