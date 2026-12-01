package app.machi.render

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Geometry of the rain/snow layer (pure): [count] camera-facing quads inside the unit cube
 * [-1, 1]³, which the renderable's transform maps onto FX_PRECIP_VOLUME. The fall itself is in
 * the vertex shader (`tools/filament/materials/precipitation.mat`), from the time alone.
 *
 * Per vertex: POSITION = the drop's place (x, 0, z), UV0 = its corner (±1, ±1),
 * CUSTOM0 = (rain cycles, snow cycles, phase 0..1, random 0..1). Cycles are whole numbers of
 * falls per [WRAP_SECONDS], so the clock can wrap without a jump.
 */
class PrecipMesh private constructor(
    val count: Int,
    val positions: FloatArray,
    val corners: FloatArray,
    val custom: FloatArray,
    val indices: ShortArray,
) {
    val vertexCount: Int get() = count * 4

    companion object {
        /** The shader's WRAP: the app wraps the animation clock at this many seconds. */
        const val WRAP_SECONDS = 480f

        /**
         * Quads in the volume, one draw call. The camera stands in the street now, so the volume
         * is the ~120 m in front of it and needs a few thousand drops to read as rain near the eye.
         */
        const val DEFAULT_COUNT = 4000

        /** Seconds per fall through the whole volume (32 m in the test quarter): rain ~8 m/s, snow ~1 m/s. */
        const val RAIN_FALL_MIN_S = 3.4f
        const val RAIN_FALL_MAX_S = 4.4f
        const val SNOW_FALL_MIN_S = 24f
        const val SNOW_FALL_MAX_S = 36f

        private val CORNERS = floatArrayOf(-1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f)

        fun build(count: Int = DEFAULT_COUNT, seed: Int = 5): PrecipMesh {
            require(count in 1..16_383) { "16-bit indices: at most 16383 quads" }
            val rnd = Random(seed)
            val positions = FloatArray(count * 4 * 3)
            val corners = FloatArray(count * 4 * 2)
            val custom = FloatArray(count * 4 * 4)
            val indices = ShortArray(count * 6)
            for (i in 0 until count) {
                val x = rnd.nextFloat() * 2f - 1f
                val z = rnd.nextFloat() * 2f - 1f
                val rain = cycles(rnd, RAIN_FALL_MIN_S, RAIN_FALL_MAX_S)
                val snow = cycles(rnd, SNOW_FALL_MIN_S, SNOW_FALL_MAX_S)
                val phase = rnd.nextFloat()
                val r = rnd.nextFloat()
                for (v in 0 until 4) {
                    val k = i * 4 + v
                    positions[k * 3] = x
                    positions[k * 3 + 1] = 0f
                    positions[k * 3 + 2] = z
                    corners[k * 2] = CORNERS[v * 2]
                    corners[k * 2 + 1] = CORNERS[v * 2 + 1]
                    custom[k * 4] = rain
                    custom[k * 4 + 1] = snow
                    custom[k * 4 + 2] = phase
                    custom[k * 4 + 3] = r
                }
                val b = i * 4
                val o = i * 6
                indices[o] = b.toShort()
                indices[o + 1] = (b + 1).toShort()
                indices[o + 2] = (b + 2).toShort()
                indices[o + 3] = b.toShort()
                indices[o + 4] = (b + 2).toShort()
                indices[o + 5] = (b + 3).toShort()
            }
            return PrecipMesh(count, positions, corners, custom, indices)
        }

        /** A whole number of falls per wrap, for a fall time between [minS] and [maxS]. */
        private fun cycles(rnd: Random, minS: Float, maxS: Float): Float {
            val seconds = minS + (maxS - minS) * rnd.nextFloat()
            return max(1, (WRAP_SECONDS / seconds).roundToInt()).toFloat()
        }
    }
}

/**
 * Colours of the particles (pure). The material is unlit, additive and its colour pre-exposed,
 * like the flat Skybox colour, so the particles are derived from the background actually set:
 * rain adds about half the sky's light, snow near-white by day and dimmed at night — a drop
 * only ever lightens the scene a little and never flashes.
 */
object PrecipLook {
    /**
     * Rain streak width and length, metres: a streak 30 m away is about 2 × 35 px on a 1280×720
     * car screen, one at the far end of the volume a hair-thin 10 px.
     */
    val RAIN_SIZE = floatArrayOf(0.06f, 1.1f)

    /** Snow flake diameter and sideways drift, metres (a flake 30 m away is about 10 px). */
    val SNOW_SIZE = floatArrayOf(0.3f, 0.6f)

    /**
     * Distance from the eye, metres: drops fade in between the first two values and out between
     * the last two. Beyond ~100 m a streak is thinner than a pixel and only speckles the skyline;
     * within ~12 m of the lens it would cross half the screen.
     */
    val DISTANCE_FADE = floatArrayOf(10f, 18f, 65f, 110f)

    /**
     * Light a streak adds to what is behind it (the layer is additive): about half the sky's,
     * so streaks read over the street, the trees and the sky and stay soft over sunlit walls; dim
     * at night.
     */
    fun rainColor(skybox: FloatArray): FloatArray {
        val lift = 0.05f * (luminance(skybox) * 5f).coerceIn(0.35f, 1f)
        return FloatArray(3) { (skybox[it] * 0.5f + lift).coerceAtMost(1f) }
    }

    /** Light a flake adds: near-white by day (flakes read as white dots), dim at night. */
    fun snowColor(skybox: FloatArray): FloatArray {
        val k = (luminance(skybox) * 2.2f + 0.08f).coerceIn(0.12f, 0.95f)
        return floatArrayOf(0.97f * k, 0.98f * k, 1.0f * k)
    }

    private fun luminance(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
}
