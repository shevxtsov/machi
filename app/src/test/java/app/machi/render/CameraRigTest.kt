package app.machi.render

import app.machi.city.CityManifest
import app.machi.city.toSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.max
import kotlin.math.tan

class CameraRigTest {

    private val setup = CameraSetup(x = 100.0, z = 120.0, heightM = 9.5, yawDeg = -30.0, pitchDeg = 2.0, fovDeg = 40.0, minAspect = 1.0)

    /** Car screens with the card panel on the left (as M1 measured them) and without it. */
    private val screens = listOf(
        Triple(800, 480, PixelRect(330, 40, 800, 480)),
        Triple(1280, 720, PixelRect(480, 0, 1280, 720)),
        Triple(1920, 1080, PixelRect(640, 0, 1920, 1080)),
        Triple(1920, 720, PixelRect(700, 0, 1920, 720)), // wide (marginheight)
        Triple(800, 480, null),
        Triple(1280, 720, null),
        Triple(1920, 720, null),
        Triple(1080, 1300, PixelRect(0, 0, 1080, 780)), // phone preview, panel at the bottom
        Triple(1080, 1300, null),
    )

    /** A point at the composition's edge: [u], [v] in −1..1 across its width and height. */
    private fun compositionPoint(s: CameraSetup, aspect: Double, u: Double, v: Double): Vec3 {
        val f = s.forward
        val right = (f cross Vec3.UP).normalized()
        val up = (right cross f).normalized()
        val ty = tan(Math.toRadians(s.fovDeg) / 2)
        return s.eye + (f + right * (u * ty * aspect) + up * (v * ty)) * 50.0
    }

    private fun pixel(p: Vec3, sol: CameraSolution, w: Int, h: Int) =
        CameraRig.ndcToPixel(CameraRig.projectToNdc(p, sol) ?: error("$p is behind the eye"), w, h)

    @Test fun compositionFillsTheStableAreaOnEveryScreen() {
        for ((w, h, stable) in screens) {
            val sol = CameraRig.solve(setup, w, h, stable)
            val area = stable ?: PixelRect(0, 0, w, h)
            val areaAspect = area.width.toDouble() / area.height
            // The composition grows wider than minAspect on wide areas: its edges are the area's.
            val aspect = max(setup.minAspect, areaAspect)
            val (l, t) = pixel(compositionPoint(setup, aspect, -1.0, 1.0), sol, w, h)
            val (r, b) = pixel(compositionPoint(setup, aspect, 1.0, -1.0), sol, w, h)
            val name = "${w}x$h $stable"
            assertEquals(name, area.left.toDouble(), l, 1.0)
            assertEquals(name, area.right.toDouble(), r, 1.0)
            if (areaAspect >= setup.minAspect) {
                // Height-limited: the composition's vertical angle spans exactly the area's height.
                assertEquals(name, area.top.toDouble(), t, 1.0)
                assertEquals(name, area.bottom.toDouble(), b, 1.0)
            } else {
                // Width-limited (portrait): the whole composition, with more sky and foreground around it.
                assertTrue(name, t >= area.top - 1.0 && b <= area.bottom + 1.0)
                assertEquals(name, (area.top + area.bottom) / 2.0, (t + b) / 2.0, 1.0)
            }
        }
    }

    @Test fun opticalAxisLandsInTheCentreOfTheStableArea() {
        for ((w, h, stable) in screens) {
            val sol = CameraRig.solve(setup, w, h, stable)
            val area = stable ?: PixelRect(0, 0, w, h)
            val (x, y) = pixel(setup.eye + setup.forward * 80.0, sol, w, h)
            assertEquals((area.left + area.right) / 2.0, x, 0.5)
            assertEquals((area.top + area.bottom) / 2.0, y, 0.5)
        }
    }

    @Test fun cameraStaysWhereTheCityPutsIt() {
        val full = CameraRig.solve(setup, 1280, 720, null)
        val panel = CameraRig.solve(setup, 1280, 720, PixelRect(480, 0, 1280, 720))
        for (s in listOf(full, panel)) {
            assertEquals(setup.eye, s.eye)
            assertEquals(1.0, (s.target - s.eye).normalized() dot setup.forward, 1e-9)
            assertTrue(s.up.y > 0.99)
        }
        // Full height free and wide enough: the surface's vertical angle is the composition's.
        assertEquals(setup.fovDeg, full.fovDeg, 1e-9)
        assertEquals(setup.fovDeg, panel.fovDeg, 1e-9)
        // A narrow free area (portrait phone) widens the view instead of moving the camera.
        val portrait = CameraRig.solve(setup, 1080, 1300, null)
        assertTrue(portrait.fovDeg > setup.fovDeg)
        assertEquals(setup.eye, portrait.eye)
    }

    @Test fun panelAtTheTopShiftsDown() {
        val sol = CameraRig.solve(setup, 1280, 720, PixelRect(0, 200, 1280, 720))
        assertEquals(0.0, sol.shiftNdcX, 1e-9)
        assertTrue(sol.shiftNdcY < 0)
    }

    @Test fun degenerateStableAreaFallsBackToFullSurface() {
        val full = CameraRig.solve(setup, 1280, 720, null)
        assertEquals(full, CameraRig.solve(setup, 1280, 720, PixelRect(0, 0, 4, 720)))
        assertEquals(full, CameraRig.solve(setup, 1280, 720, PixelRect(900, 0, 100, 720)))
    }

    @Test fun headingAndPitch() {
        fun dir(yaw: Double, pitch: Double) = setup.copy(yawDeg = yaw, pitchDeg = pitch).forward
        assertEquals(Vec3(0.0, 0.0, -1.0), dir(0.0, 0.0).round()) // north
        assertEquals(Vec3(1.0, 0.0, 0.0), dir(90.0, 0.0).round()) // east
        assertEquals(Vec3(0.0, 0.0, 1.0), dir(180.0, 0.0).round()) // south
        assertEquals(-Math.sin(Math.toRadians(10.0)), dir(0.0, 10.0).y, 1e-12) // looks down
    }

    @Test fun clippingPlanesCoverTheScene() {
        val bounds = SceneBounds(Vec3(9.0, 25.0, 14.0), Vec3(109.0, 30.0, 100.0))
        val sol = CameraRig.solve(setup, 1280, 720, null, bounds)
        assertEquals(CameraRig.NEAR, sol.near, 0.0)
        assertTrue(bounds.corners.all { (it - sol.eye).length() < sol.far })
        assertEquals(CameraRig.DEFAULT_FAR, CameraRig.solve(setup, 1280, 720, null).far, 0.0)
        assertEquals(CameraRig.DEFAULT_FOCUS, sol.focusDistance, 0.0)
        assertFalse("no focus, no depth of field", sol.depthOfField)
        val focused = CameraRig.solve(setup.copy(focusM = 43.0), 1280, 720, null)
        assertEquals(43.0, focused.focusDistance, 0.0)
        assertTrue(focused.depthOfField)
    }

    @Test fun pointsBehindTheEyeDoNotProject() {
        val sol = CameraRig.solve(setup, 1280, 720, null)
        assertNull(CameraRig.projectToNdc(setup.eye - setup.forward * 10.0, sol))
    }

    @Test fun debugCameraStaysSane() {
        val wild = setup.copy(heightM = -3.0, yawDeg = 545.0, pitchDeg = 120.0, fovDeg = 2.0).clamped()
        assertEquals(CameraSetup.MIN_HEIGHT, wild.heightM, 0.0)
        assertEquals(-175.0, wild.yawDeg, 1e-9)
        assertEquals(CameraSetup.MAX_PITCH, wild.pitchDeg, 0.0)
        assertEquals(CameraSetup.MIN_FOV, wild.fovDeg, 0.0)
        assertEquals(setup, setup.clamped())
    }

    /**
     * The shipped Osaka view (city.json + the test quarter): on every car screen, with the card
     * panel too, the top of the observation tower and the torii in front of the shrine stay inside
     * the part of the screen the panel leaves free.
     */
    @Test fun osakaKeepsTheTowerAndTheShrineOnScreen() {
        val camera = CityManifest.parse(File("src/main/assets/cities/osaka/city.json").readText()).camera.toSetup()
        val towerTop = Vec3(57.0, 58.75, -45.0)
        val torii = listOf(Vec3(84.0, 6.2, 94.0), Vec3(81.5, 0.15, 94.0), Vec3(86.5, 0.15, 94.0))
        for ((w, h, stable) in screens) {
            val sol = CameraRig.solve(camera, w, h, stable)
            val area = stable ?: PixelRect(0, 0, w, h)
            for (p in torii + towerTop) {
                val (x, y) = pixel(p, sol, w, h)
                val name = "${w}x$h $stable: $p at ($x, $y)"
                assertTrue(name, x > area.left && x < area.right && y > area.top && y < area.bottom)
            }
        }
    }

    private fun Vec3.round() = Vec3(Math.round(x).toDouble(), Math.round(y).toDouble(), Math.round(z).toDouble())
}
