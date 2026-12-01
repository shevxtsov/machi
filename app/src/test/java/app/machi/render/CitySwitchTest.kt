package app.machi.render

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** M6: a city switch keeps the old city on screen until the new one is ready, and nothing leaks across. */
class CitySwitchTest {

    private val poseA = CameraSetup(x = 1.0)
    private val poseB = CameraSetup(x = 2.0)

    @Test fun firstCityTakesOverAtOnce() {
        val s = CitySwitch<String, Int>()
        assertEquals(CitySwitch.Request.LOAD_NOW, s.request("a", sceneOnScreen = false))
        assertEquals("a", s.shown)
        assertFalse(s.switching)
        // Its light and its debug camera apply while the scene is still loading (background only).
        assertTrue(s.frame(1))
        assertTrue(s.cameraOverride(poseA))
        assertEquals(poseA, s.override)
        assertEquals(CitySwitch.Request.SAME, s.request("a", sceneOnScreen = true))
    }

    @Test fun newCityWaitsBehindTheOldOneAndSwapsInOneGo() {
        val s = CitySwitch<String, Int>()
        s.request("a", sceneOnScreen = false)
        s.cameraOverride(poseA)
        assertEquals(CitySwitch.Request.LOAD_BEHIND, s.request("b", sceneOnScreen = true))
        assertTrue(s.switching)
        assertEquals("a", s.shown)

        // Frames and poses made for b do not touch a's scene...
        assertFalse(s.frame(10))
        assertFalse(s.frame(11))
        assertFalse(s.cameraOverride(poseB))
        assertEquals("a's debug camera stays on a", poseA, s.override)

        // ...and arrive together with b's scene: the latest frame, b's own pose.
        assertEquals(11, s.swap())
        assertEquals("b", s.shown)
        assertFalse(s.switching)
        assertEquals(poseB, s.override)
        assertTrue(s.frame(12))
    }

    @Test fun debugPoseNeverMovesToAnotherCity() {
        val s = CitySwitch<String, Int>()
        s.request("a", sceneOnScreen = false)
        s.cameraOverride(poseA)
        s.request("b", sceneOnScreen = true)
        // b has no pose of its own (nobody sent one): its city.json camera, not a's tuned one.
        s.swap()
        assertNull(s.override)
    }

    @Test fun backToTheShownCityCancelsTheLoad() {
        val s = CitySwitch<String, Int>()
        s.request("a", sceneOnScreen = false)
        s.request("b", sceneOnScreen = true)
        assertFalse(s.frame(10))
        assertEquals(CitySwitch.Request.BACK, s.request("a", sceneOnScreen = true))
        assertFalse(s.switching)
        assertEquals("a", s.shown)
        // a's frames go straight on screen again; nothing of b is held any more.
        assertTrue(s.frame(1))
        assertNull(s.swap())
        assertEquals("a", s.shown)
    }

    @Test fun anotherCityWhileLoadingReplacesTheTarget() {
        val s = CitySwitch<String, Int>()
        s.request("a", sceneOnScreen = false)
        s.request("b", sceneOnScreen = true)
        s.frame(10)
        assertEquals(CitySwitch.Request.LOAD_BEHIND, s.request("c", sceneOnScreen = true))
        assertEquals("c", s.target)
        assertNull("b's frame is dropped", s.swap())
        assertEquals("c", s.shown)
    }

    @Test fun noSceneOnScreenMeansTheNewCityTakesOverAtOnce() {
        // a's scene failed to load (or is still loading): nothing to keep, b's light applies now.
        val s = CitySwitch<String, Int>()
        s.request("a", sceneOnScreen = false)
        assertEquals(CitySwitch.Request.LOAD_NOW, s.request("b", sceneOnScreen = false))
        assertEquals("b", s.shown)
        assertTrue(s.frame(10))
        // And back to a while b is loading: a loads again (it was never on screen).
        assertEquals(CitySwitch.Request.LOAD_NOW, s.request("a", sceneOnScreen = false))
    }

    /** A scene that records what it is told, applying the same switch rules as the renderer. */
    private class RecordingScene : CityScene<String, String> {
        val calls = ArrayList<String>()
        override fun loadCity(city: String) { calls += "load $city" }
        override fun setFrame(frame: String) { calls += "frame $frame" }
        override fun setCameraOverride(setup: CameraSetup?) { calls += "pose ${setup?.x}" }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun followCityLoadsFirstAndNeverMixesCities() = runTest(UnconfinedTestDispatcher()) {
        val chosen = MutableStateFlow("osaka")
        val weather = MutableStateFlow(1)
        val poses = MutableStateFlow(mapOf("osaka" to 7.0))
        val scene = RecordingScene()
        val job = launch {
            scene.followCity(
                city = chosen,
                frames = { c -> weather.map { "$c/$it" } },
                cameraOverride = { c -> poses.map { it[c]?.let { x -> CameraSetup(x = x) } } },
            )
        }
        weather.value = 2
        chosen.value = "sapporo"
        weather.value = 3
        poses.value = poses.value + ("sapporo" to 9.0)
        chosen.value = "osaka"
        job.cancel()

        // Each city's calls start with its load and contain nothing of another city. (Pose and
        // frame of one city may come in either order: both are for the city just loaded.)
        val segments = scene.calls.fold(mutableListOf<MutableList<String>>()) { acc, call ->
            if (call.startsWith("load ")) acc += mutableListOf(call) else acc.last() += call
            acc
        }
        assertEquals(listOf("load osaka", "load sapporo", "load osaka"), segments.map { it.first() })
        fun frames(i: Int) = segments[i].filter { it.startsWith("frame") }
        fun poses(i: Int) = segments[i].filter { it.startsWith("pose") }
        assertEquals(listOf("frame osaka/1", "frame osaka/2"), frames(0))
        assertEquals(listOf("pose 7.0"), poses(0))
        assertEquals(listOf("frame sapporo/2", "frame sapporo/3"), frames(1))
        assertEquals("osaka's tuned camera never reaches sapporo", listOf("pose null", "pose 9.0"), poses(1))
        assertEquals(listOf("frame osaka/3"), frames(2))
        assertEquals(listOf("pose 7.0"), poses(2))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun followCityReportsFramesWithTheirCity() = runTest(UnconfinedTestDispatcher()) {
        val seen = ArrayList<Pair<String, String>>()
        val job = launch {
            RecordingScene().followCity(
                city = flowOf("a"),
                frames = { c -> flowOf("$c-frame") },
                cameraOverride = { flowOf(null) },
            ) { c, f -> seen += c to f }
        }
        job.cancel()
        assertEquals(listOf("a" to "a-frame"), seen)
    }
}
