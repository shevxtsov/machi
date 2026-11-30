package app.machi.render

import kotlin.math.ln
import kotlin.math.pow

/**
 * Background colour compensation for Filament's AgX tone mapper (pure, unit-tested).
 *
 * The flat background is a Skybox colour, and the Skybox goes through tone mapping like the
 * rest of the frame (M1 measured "#CFE3F2" → "#B8C0C5" on screen). A translucent view over
 * the renderer's clear colour would avoid that, but depth of field writes an opaque alpha.
 * So the colour from city.json is passed through the inverse of AgX: what reaches the screen
 * is the colour written in city.json (before the preset's own grading, which tints the
 * background the same way as the scene).
 *
 * The model follows Filament's AgxToneMapper (Blender's AgX base, Rec.2020 working space):
 * inset matrix → log2 encoding → sigmoid polynomial → outset matrix → gamma 2.2.
 */
object AgxInverse {

    /** Linear sRGB colour the tone mapper turns into [linearTarget] (also linear sRGB). */
    fun skyboxColorFor(linearTarget: FloatArray): FloatArray {
        val y = mul(REC2020_FROM_SRGB, linearTarget.map { it.toDouble().coerceIn(1e-6, 1.0) }.toDoubleArray())
        val encoded = y.map { it.coerceIn(0.0, 1.0).pow(1.0 / 2.2) }.toDoubleArray()
        val sig = mul(OUTSET_INV, encoded)
        val w = DoubleArray(3) { i ->
            val t = invertSigmoid(sig[i])
            2.0.pow(t * (MAX_EV - MIN_EV) + MIN_EV)
        }
        val x = mul(INSET_INV, w)
        return mul(SRGB_FROM_REC2020, x).map { it.coerceAtLeast(0.0).toFloat() }.toFloatArray()
    }

    /** Forward model (what Filament draws for a linear sRGB input), for tests and checks. */
    fun toneMap(linear: FloatArray): FloatArray {
        var v = mul(REC2020_FROM_SRGB, linear.map { it.toDouble().coerceAtLeast(0.0) }.toDoubleArray())
        v = mul(INSET, v)
        v = v.map { ((log2(it.coerceAtLeast(1e-10)) - MIN_EV) / (MAX_EV - MIN_EV)).coerceIn(0.0, 1.0) }.toDoubleArray()
        v = v.map(::sigmoid).toDoubleArray()
        v = mul(OUTSET, v)
        v = v.map { it.coerceAtLeast(0.0).pow(2.2).coerceIn(0.0, 1.0) }.toDoubleArray()
        return mul(SRGB_FROM_REC2020, v).map { it.toFloat() }.toFloatArray()
    }

    private fun sigmoid(x: Double): Double {
        val x2 = x * x
        val x4 = x2 * x2
        val x6 = x4 * x2
        return -17.86 * x6 * x + 78.01 * x6 - 126.7 * x4 * x + 92.06 * x4 - 28.72 * x2 * x + 4.361 * x2 - 0.1718 * x + 0.002857
    }

    /** The polynomial rises monotonically on [0, 1]; bisection is exact enough and cheap. */
    private fun invertSigmoid(y: Double): Double {
        var lo = 0.0
        var hi = 1.0
        if (y <= sigmoid(lo)) return lo
        if (y >= sigmoid(hi)) return hi
        repeat(40) {
            val mid = (lo + hi) / 2
            if (sigmoid(mid) < y) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    private fun log2(x: Double) = ln(x) / ln(2.0)

    private fun mul(m: Array<DoubleArray>, v: DoubleArray) = DoubleArray(3) { r -> m[r][0] * v[0] + m[r][1] * v[1] + m[r][2] * v[2] }

    private fun inverse(m: Array<DoubleArray>): Array<DoubleArray> {
        val (a, b, c) = m[0].let { Triple(it[0], it[1], it[2]) }
        val (d, e, f) = m[1].let { Triple(it[0], it[1], it[2]) }
        val (g, h, i) = m[2].let { Triple(it[0], it[1], it[2]) }
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        return arrayOf(
            doubleArrayOf((e * i - f * h) / det, (c * h - b * i) / det, (b * f - c * e) / det),
            doubleArrayOf((f * g - d * i) / det, (a * i - c * g) / det, (c * d - a * f) / det),
            doubleArrayOf((d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det),
        )
    }

    private const val MIN_EV = -12.47393
    private const val MAX_EV = 4.026069

    private val INSET = arrayOf(
        doubleArrayOf(0.856627153315983, 0.0951212405381588, 0.0482516061458583),
        doubleArrayOf(0.137318972929847, 0.761241990602591, 0.101439036467562),
        doubleArrayOf(0.11189821299995, 0.0767994186031903, 0.811302368396859),
    )
    private val OUTSET_INV = arrayOf(
        doubleArrayOf(0.899796955911611, 0.0871996192028351, 0.013003424885555),
        doubleArrayOf(0.11142098895748, 0.875575586156966, 0.0130034248855548),
        doubleArrayOf(0.11142098895748, 0.0871996192028349, 0.801379391839686),
    )
    private val INSET_INV = inverse(INSET)
    private val OUTSET = inverse(OUTSET_INV)

    private val REC2020_FROM_SRGB = arrayOf(
        doubleArrayOf(0.6274040, 0.3292820, 0.0433136),
        doubleArrayOf(0.0690970, 0.9195400, 0.0113612),
        doubleArrayOf(0.0163916, 0.0880132, 0.8955950),
    )
    private val SRGB_FROM_REC2020 = inverse(REC2020_FROM_SRGB)
}
