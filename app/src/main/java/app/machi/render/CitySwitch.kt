package app.machi.render

/**
 * Which city a renderer shows and which one it is loading (M6). Pure bookkeeping, so the rules of
 * a switch are unit-tested without Filament:
 *
 * - The old city stays on screen — its scene, light, camera and debug camera — until the new
 *   city's scene is fully loaded; then everything changes in one frame ([swap]). No half-loaded
 *   scene, no flat background in between, and in static mode the switch costs exactly one frame.
 * - Frames and debug camera poses for the new city that arrive meanwhile are held, never applied
 *   to the old scene; a debug pose belongs to one city and never reaches another.
 * - With no scene on screen yet (the first city, or a scene that failed to load) the new city's
 *   light and camera apply at once and its scene appears when loaded, as at start-up.
 * - Asking for the shown city again while another one loads cancels that load ([Request.BACK]).
 *
 * [C] is the city (equality decides "the same city"), [F] the frame type.
 */
class CitySwitch<C : Any, F : Any> {

    enum class Request {
        /** Already there (or already loading it): nothing to do. */
        SAME,

        /** Back to the city on screen while another one was loading: cancel that load. */
        BACK,

        /** Load it behind the scene on screen; [swap] once it is ready. */
        LOAD_BEHIND,

        /** Nothing is on screen: the city's light and camera apply now, its scene when loaded. */
        LOAD_NOW,
    }

    /** The city on screen: its light and camera, and its scene once loaded. */
    var shown: C? = null
        private set

    /** The city asked for last; the same as [shown] unless a switch is under way. */
    var target: C? = null
        private set

    /** Debug camera of the city on screen (null = its city.json camera). */
    var override: CameraSetup? = null
        private set

    private var targetOverride: CameraSetup? = null
    private var heldFrame: F? = null

    /** A new city is loading behind the one on screen. */
    val switching: Boolean get() = target != null && target != shown

    /** [sceneOnScreen]: the shown city's scene is drawn (not just the background colour). */
    fun request(city: C, sceneOnScreen: Boolean): Request {
        if (city == target) return Request.SAME
        target = city
        // A debug pose belongs to the city it was made for; the new city's own comes after this call.
        targetOverride = null
        heldFrame = null
        if (city == shown && sceneOnScreen) return Request.BACK
        if (sceneOnScreen) return Request.LOAD_BEHIND
        shown = city
        override = null
        return Request.LOAD_NOW
    }

    /** A frame computed for [target]: true = show it now, false = held until [swap]. */
    fun frame(frame: F): Boolean {
        if (!switching) return true
        heldFrame = frame
        return false
    }

    /** The debug pose for [target]: true = apply it now, false = held until [swap]. */
    fun cameraOverride(setup: CameraSetup?): Boolean {
        targetOverride = setup
        if (switching) return false
        override = setup
        return true
    }

    /** The target city's scene is ready: it goes on screen with the frame held for it (if any). */
    fun swap(): F? {
        shown = target
        override = targetOverride
        val f = heldFrame
        heldFrame = null
        return f
    }
}
