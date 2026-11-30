package app.machi.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class CameraRigTest {

    private val setup = CameraSetup(fovDeg = 22.0, pitchDeg = 38.0, yawDeg = 45.0, margin = 0.08)

    /** Plinth 80×80 m with a 30 m building, like the M1 test scene. */
    private val bounds = SceneBounds(center = Vec3(0.0, 13.0, 0.0), halfExtent = Vec3(40.0, 19.0, 40.0))

    private fun projectedRect(s: CameraSolution, w: Int, h: Int): DoubleArray {
        var l = Double.MAX_VALUE; var r = -Double.MAX_VALUE
        var t = Double.MAX_VALUE; var b = -Double.MAX_VALUE
        for (c in bounds.corners) {
            val (px, py) = CameraRig.ndcToPixel(CameraRig.projectToNdc(c, s), w, h)
            l = min(l, px); r = max(r, px); t = min(t, py); b = max(b, py)
        }
        return doubleArrayOf(l, t, r, b)
    }

    private fun assertFitsAndCentred(w: Int, h: Int, stable: PixelRect?) {
        val s = CameraRig.solve(setup, bounds, w, h, stable)
        val area = stable ?: PixelRect(0, 0, w, h)
        val (l, t, r, b) = projectedRect(s, w, h).toList()
        val tol = 1.0
        assertTrue("left $l < ${area.left}", l >= area.left - tol)
        assertTrue("top $t < ${area.top}", t >= area.top - tol)
        assertTrue("right $r > ${area.right}", r <= area.right + tol)
        assertTrue("bottom $b > ${area.bottom}", b <= area.bottom + tol)

        // Centred in the stable area.
        assertEquals((area.left + area.right) / 2.0, (l + r) / 2.0, 1.0)
        assertEquals((area.top + area.bottom) / 2.0, (t + b) / 2.0, 1.0)

        // Tight on the limiting axis: the margin is ~8% of the area on each side.
        val fillX = (r - l) / area.width
        val fillY = (b - t) / area.height
        assertEquals(1.0 - 2 * setup.margin, max(fillX, fillY), 0.01)
    }

    @Test fun fitsFullSurface_800x480() = assertFitsAndCentred(800, 480, null)

    @Test fun fitsFullSurface_1920x1080() = assertFitsAndCentred(1920, 1080, null)

    @Test fun fitsRightOfLeftPanel_1280x720() =
        assertFitsAndCentred(1280, 720, PixelRect(480, 0, 1280, 720))

    @Test fun fitsRightOfLeftPanel_800x480() =
        assertFitsAndCentred(800, 480, PixelRect(330, 40, 800, 480))

    @Test fun fitsWideScreen() = assertFitsAndCentred(1920, 720, PixelRect(700, 0, 1920, 720))

    @Test fun fitsAbovePortraitBottomSheet() = assertFitsAndCentred(1080, 1920, PixelRect(0, 0, 1080, 1150))

    @Test fun degenerateStableAreaFallsBackToFullSurface() {
        val full = CameraRig.solve(setup, bounds, 1280, 720, null)
        val sliver = CameraRig.solve(setup, bounds, 1280, 720, PixelRect(0, 0, 4, 720))
        assertEquals(full.distance, sliver.distance, 1e-6)
    }

    @Test fun smallerStableAreaMovesCameraBack() {
        val full = CameraRig.solve(setup, bounds, 1280, 720, null)
        val half = CameraRig.solve(setup, bounds, 1280, 720, PixelRect(640, 0, 1280, 720))
        assertTrue(half.distance > full.distance)
    }

    @Test fun fitPointsCentreTheActualSilhouette() {
        // Plinth 80×6×80 under a 30 m cube: the asset box overshoots above the cube's roof.
        val plinth = SceneBounds(Vec3(0.0, -3.0, 0.0), Vec3(40.0, 3.0, 40.0)).corners
        val cube = SceneBounds(Vec3(0.0, 15.0, 0.0), Vec3(15.0, 15.0, 15.0)).corners
        val points = plinth + cube
        val stable = PixelRect(0, 0, 1080, 980)
        val s = CameraRig.solve(setup, bounds, 1080, 1640, stable, points)
        var t = Double.MAX_VALUE; var b = -Double.MAX_VALUE
        for (p in points) {
            val (_, py) = CameraRig.ndcToPixel(CameraRig.projectToNdc(p, s), 1080, 1640)
            t = min(t, py); b = max(b, py)
        }
        assertEquals(490.0, (t + b) / 2.0, 1.0)
    }

    @Test fun cameraLooksDownAtPitch() {
        val s = CameraRig.solve(setup, bounds, 1280, 720, null)
        val dir = (s.eye - s.target).normalized()
        assertEquals(Math.sin(Math.toRadians(setup.pitchDeg)), dir.y, 1e-9)
        assertTrue(s.near > 0 && s.near < s.distance && s.far > s.distance)
    }
}
