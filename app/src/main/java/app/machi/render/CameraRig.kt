package app.machi.render

import java.util.Locale
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Minimal double-precision vector for camera math (kept free of Android/Filament types for unit tests). */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(this dot this)
    fun normalized(): Vec3 = length().let { if (it == 0.0) this else this * (1.0 / it) }

    companion object {
        val UP = Vec3(0.0, 1.0, 0.0)
    }
}

/** Axis-aligned bounds of the scene (from the meshes of the loaded asset). */
data class SceneBounds(val center: Vec3, val halfExtent: Vec3) {
    val corners: List<Vec3>
        get() = buildList {
            for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) for (sz in intArrayOf(-1, 1)) {
                add(Vec3(center.x + sx * halfExtent.x, center.y + sy * halfExtent.y, center.z + sz * halfExtent.z))
            }
        }
    val radius: Double get() = halfExtent.length()
}

/** Rectangle in surface pixels, top-left origin (same convention as android.graphics.Rect). */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun isEmpty() = width <= 0 || height <= 0
}

/**
 * Where the camera stands and what it frames (city.json `camera`). Scene coordinates: x east,
 * y up, z south, metres; the origin is the centre of the block at ground level.
 *
 * The camera stands at ([x], [heightM], [z]) — a window two or three storeys up — and looks
 * along the heading [yawDeg], tilted [pitchDeg] below the horizon. The "composition" is what
 * a camera with the vertical angle [fovDeg] would see: it always fits into the stable area
 * (the part of the screen the card panel leaves free), at least [minAspect] times as wide as
 * it is high. The rest of the surface shows more of the same view around it.
 */
data class CameraSetup(
    val x: Double = 0.0,
    val z: Double = 0.0,
    /** Eye height above the ground, m. */
    val heightM: Double = 9.0,
    /** Heading: 0 = north (−Z), 90 = east (+X), like the sun's azimuth in the presets. */
    val yawDeg: Double = 0.0,
    /** Tilt below the horizon; positive looks down. */
    val pitchDeg: Double = 2.0,
    /** Vertical angle of the composition. */
    val fovDeg: Double = 40.0,
    /** The composition is at least this many times wider than high (a narrow stable area widens the view). */
    val minAspect: Double = 1.0,
    /**
     * Depth of field of static frames: the distance to the sharp plane, m. 0 = no depth of field
     * (the "miniature" blur suits a view from high above, not a window a few storeys up).
     */
    val focusM: Double = 0.0,
) {
    val eye: Vec3 get() = Vec3(x, heightM, z)

    /** Unit view direction. */
    val forward: Vec3
        get() {
            val yaw = Math.toRadians(yawDeg)
            val pitch = Math.toRadians(pitchDeg)
            return Vec3(sin(yaw) * cos(pitch), -sin(pitch), -cos(yaw) * cos(pitch))
        }

    /** Ranges the debug camera keeps to: no camera under the ground, upside down or in a fisheye. */
    fun clamped(): CameraSetup = copy(
        heightM = heightM.coerceIn(MIN_HEIGHT, MAX_HEIGHT),
        yawDeg = ((yawDeg + 180.0).mod(360.0)) - 180.0,
        pitchDeg = pitchDeg.coerceIn(MIN_PITCH, MAX_PITCH),
        fovDeg = fovDeg.coerceIn(MIN_FOV, MAX_FOV),
        minAspect = minAspect.coerceIn(0.5, 3.0),
    )

    /** The `camera` object for city.json, as the debug preview copies it to the clipboard. */
    fun toCityJson(): String = String.format(
        Locale.US,
        """"camera": { "position": [%s, %s], "heightM": %s, "yawDeg": %s, "pitchDeg": %s, "fovDeg": %s, "minAspect": %s, "focusM": %s }""",
        num(x), num(z), num(heightM), num(yawDeg), num(pitchDeg), num(fovDeg), num(minAspect), num(focusM),
    )

    companion object {
        const val MIN_HEIGHT = 1.5
        const val MAX_HEIGHT = 120.0
        const val MIN_PITCH = -30.0
        const val MAX_PITCH = 80.0
        const val MIN_FOV = 10.0
        const val MAX_FOV = 90.0

        /** One decimal, no trailing ".0" — what a person would type into city.json. */
        private fun num(v: Double): String {
            val r = Math.round(v * 10.0) / 10.0
            return if (r == Math.rint(r)) r.toLong().toString() else String.format(Locale.US, "%.1f", r)
        }
    }
}

/** Everything needed to configure a Filament camera. Shift is in NDC units (−1..1 spans the viewport). */
data class CameraSolution(
    val eye: Vec3,
    val target: Vec3,
    val up: Vec3,
    /** Vertical angle of the whole surface (the composition's angle grows with the area around it). */
    val fovDeg: Double,
    val aspect: Double,
    val near: Double,
    val far: Double,
    val shiftNdcX: Double,
    val shiftNdcY: Double,
    /** Where the composition's subject is, m: the sharp plane, and where the fog begins to build up. */
    val focusDistance: Double,
    /** The city asks for depth of field ([CameraSetup.focusM] > 0). */
    val depthOfField: Boolean = false,
)

/**
 * Frames the view of the city's camera into the stable area — the part of the surface not
 * covered by the card panel.
 *
 * The camera never moves: it stays where city.json puts it. Only the lens adapts to the
 * screen. The composition (vertical angle `fovDeg`, at least `minAspect` wide) is scaled to the
 * largest size that fits the stable area — so neither the top of the tower nor the foreground
 * leave it — and the projection is shifted (Filament `Camera.setShift`) so the composition's
 * centre lands in the centre of the stable area. The rest of the surface, under the panel
 * included, shows the same view around it: the vertical angle of the whole surface follows from
 * the scale.
 */
object CameraRig {

    /** Nothing in the scene comes closer to the eye than this, m. */
    const val NEAR = 1.0

    /** Without bounds (the scene is still loading), m. */
    const val DEFAULT_FAR = 1000.0

    /** Subject distance when city.json gives no focus: about where a street-level view has its subject, m. */
    const val DEFAULT_FOCUS = 40.0

    fun solve(
        setup: CameraSetup,
        viewportWidth: Int,
        viewportHeight: Int,
        stableArea: PixelRect?,
        bounds: SceneBounds? = null,
    ): CameraSolution {
        val w = max(1, viewportWidth).toDouble()
        val h = max(1, viewportHeight).toDouble()
        val stable = clampStable(stableArea, viewportWidth, viewportHeight)

        // The composition in tangent space: half-height tanY, half-width at least tanY * minAspect.
        val tanY = tan(Math.toRadians(setup.fovDeg.coerceIn(CameraSetup.MIN_FOV, CameraSetup.MAX_FOV)) / 2.0)
        val tanX = tanY * setup.minAspect.coerceAtLeast(0.1)
        // Tangent per pixel: the larger of what the height and the width of the stable area need.
        val perPixel = max(2.0 * tanY / stable.height, 2.0 * tanX / stable.width)
        val fov = Math.toDegrees(2.0 * atan(perPixel * h / 2.0))

        val eye = setup.eye
        val forward = setup.forward
        val right = (forward cross Vec3.UP).normalized()
        val up = (right cross forward).normalized()
        val far = bounds?.let { b -> b.corners.maxOf { (it - eye).length() } * 1.05 + 10.0 } ?: DEFAULT_FAR

        return CameraSolution(
            eye = eye,
            target = eye + forward * 100.0,
            up = up,
            fovDeg = fov,
            aspect = w / h,
            near = NEAR,
            far = max(far, NEAR * 10.0),
            // The optical axis goes through the centre of the stable area.
            shiftNdcX = (stable.left + stable.right) / w - 1.0,
            shiftNdcY = 1.0 - (stable.top + stable.bottom) / h,
            focusDistance = if (setup.focusM > 0.0) setup.focusM else DEFAULT_FOCUS,
            depthOfField = setup.focusM > 0.0,
        )
    }

    /** Projects a world point to NDC using the same model as Filament (perspective + shift); null behind the eye. */
    fun projectToNdc(p: Vec3, s: CameraSolution): Pair<Double, Double>? {
        val forward = (s.target - s.eye).normalized()
        val right = (forward cross s.up).normalized()
        val up = (right cross forward).normalized()
        val rel = p - s.eye
        val depth = rel dot forward
        if (depth <= 0.0) return null
        val tanY = tan(Math.toRadians(s.fovDeg) / 2.0)
        val tanX = tanY * s.aspect
        return Pair(
            (rel dot right) / (depth * tanX) + s.shiftNdcX,
            (rel dot up) / (depth * tanY) + s.shiftNdcY,
        )
    }

    /** NDC → pixel coordinates with a top-left origin. */
    fun ndcToPixel(ndc: Pair<Double, Double>, viewportWidth: Int, viewportHeight: Int): Pair<Double, Double> =
        Pair((ndc.first + 1.0) / 2.0 * viewportWidth, (1.0 - ndc.second) / 2.0 * viewportHeight)

    private fun clampStable(area: PixelRect?, w: Int, h: Int): PixelRect {
        val full = PixelRect(0, 0, max(1, w), max(1, h))
        if (area == null || area.isEmpty()) return full
        val clamped = PixelRect(
            area.left.coerceIn(0, full.right), area.top.coerceIn(0, full.bottom),
            area.right.coerceIn(0, full.right), area.bottom.coerceIn(0, full.bottom),
        )
        // A sliver is useless for the scene; fall back to the full surface.
        return if (clamped.width < 16 || clamped.height < 16) full else clamped
    }
}
