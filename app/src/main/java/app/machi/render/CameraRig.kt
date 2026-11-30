package app.machi.render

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

/** Axis-aligned bounds of the scene (from FilamentAsset.boundingBox). */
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

/** Camera parameters from city.json. Angles in degrees. */
data class CameraSetup(
    val fovDeg: Double = 22.0,
    val pitchDeg: Double = 38.0,
    val yawDeg: Double = 45.0,
    val distanceM: Double = 420.0,
    /** Free space around the block, as a fraction of the stable area on each side. */
    val margin: Double = 0.08,
)

/** Everything needed to configure a Filament camera. Shift is in NDC units (−1..1 spans the viewport). */
data class CameraSolution(
    val eye: Vec3,
    val target: Vec3,
    val up: Vec3,
    val fovDeg: Double,
    val aspect: Double,
    val near: Double,
    val far: Double,
    val shiftNdcX: Double,
    val shiftNdcY: Double,
) {
    val distance: Double get() = (eye - target).length()
}

/**
 * Places the camera so the whole block fits into the stable area — the part of the
 * surface not covered by the card panel — and is centred in it.
 *
 * Steps: orbit the camera around the scene centre (yaw/pitch, narrow vertical FOV for a
 * "toy isometric" look), find the smallest distance at which the projected bounding box fits
 * into the stable area minus the margin, then shift the projection so the projected box is
 * centred in the stable area (Filament `Camera.setShift`).
 */
object CameraRig {

    fun solve(
        setup: CameraSetup,
        bounds: SceneBounds?,
        viewportWidth: Int,
        viewportHeight: Int,
        stableArea: PixelRect?,
        /**
         * Points whose projection must fit (e.g. corners of every mesh's box). Tighter than the
         * corners of [bounds], which overshoot for a tall building on a wide plinth.
         */
        fitPoints: List<Vec3>? = null,
    ): CameraSolution {
        val w = max(1, viewportWidth).toDouble()
        val h = max(1, viewportHeight).toDouble()
        val aspect = w / h
        val target = bounds?.center ?: Vec3(0.0, 0.0, 0.0)
        val dir = directionToEye(setup)
        val forward = dir * -1.0
        val right = (forward cross Vec3.UP).normalized()
        val up = (right cross forward).normalized()

        val stable = clampStable(stableArea, viewportWidth, viewportHeight)
        // Half sizes of the stable area in NDC (the full viewport is 2 units across).
        val keep = (1.0 - 2.0 * setup.margin).coerceIn(0.1, 1.0)
        val allowedHalfX = stable.width / w * keep
        val allowedHalfY = stable.height / h * keep
        val stableCenterX = (stable.left + stable.right) / w - 1.0
        val stableCenterY = 1.0 - (stable.top + stable.bottom) / h

        val tanY = tan(Math.toRadians(setup.fovDeg) / 2.0)
        val tanX = tanY * aspect

        if (bounds == null) {
            val eye = target + dir * setup.distanceM
            return CameraSolution(
                eye, target, up, setup.fovDeg, aspect,
                near = 1.0, far = setup.distanceM * 2.0,
                shiftNdcX = stableCenterX, shiftNdcY = stableCenterY,
            )
        }

        // Corners in camera space: x right, y up, z towards the eye.
        val local = (fitPoints?.takeIf { it.isNotEmpty() } ?: bounds.corners).map { c ->
            val rel = c - target
            Vec3(rel dot right, rel dot up, rel dot dir)
        }
        val maxZ = local.maxOf { it.z }

        fun extents(d: Double): DoubleArray {
            var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE
            var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
            for (p in local) {
                val depth = d - p.z
                val px = p.x / (depth * tanX)
                val py = p.y / (depth * tanY)
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py
            }
            return doubleArrayOf(minX, maxX, minY, maxY)
        }

        fun fits(d: Double): Boolean {
            val e = extents(d)
            return (e[1] - e[0]) <= 2.0 * allowedHalfX && (e[3] - e[2]) <= 2.0 * allowedHalfY
        }

        // Projected size shrinks monotonically with distance: binary search the closest fit.
        var lo = maxZ + 0.01 + bounds.radius * 0.01
        var hi = max(lo * 2.0, bounds.radius * 4.0)
        var guard = 0
        while (!fits(hi) && guard++ < 60) hi *= 2.0
        repeat(60) {
            val mid = (lo + hi) / 2.0
            if (fits(mid)) hi = mid else lo = mid
        }
        val distance = hi
        val e = extents(distance)
        val projCenterX = (e[0] + e[1]) / 2.0
        val projCenterY = (e[2] + e[3]) / 2.0

        val eye = target + dir * distance
        val radius = bounds.radius
        return CameraSolution(
            eye = eye,
            target = target,
            up = up,
            fovDeg = setup.fovDeg,
            aspect = aspect,
            near = max(0.5, distance - radius * 1.5),
            far = distance + radius * 1.5 + 10.0,
            shiftNdcX = stableCenterX - projCenterX,
            shiftNdcY = stableCenterY - projCenterY,
        )
    }

    /** Projects a world point to NDC using the same model as Filament (perspective + shift). */
    fun projectToNdc(p: Vec3, s: CameraSolution): Pair<Double, Double> {
        val dir = (s.eye - s.target).normalized()
        val forward = dir * -1.0
        val right = (forward cross Vec3.UP).normalized()
        val up = (right cross forward).normalized()
        val rel = p - s.eye
        val depth = -(rel dot dir)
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

    /** Unit vector from the target towards the eye. Yaw rotates around +Y starting from +Z. */
    fun directionToEye(setup: CameraSetup): Vec3 {
        val yaw = Math.toRadians(setup.yawDeg)
        val pitch = Math.toRadians(setup.pitchDeg)
        return Vec3(sin(yaw) * cos(pitch), sin(pitch), cos(yaw) * cos(pitch))
    }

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
