package app.machi.render

import kotlin.math.pow

/** sRGB hex colours (as written in city.json) → linear floats (as Filament expects). */
object Colors {
    fun parseSrgb(hex: String): FloatArray {
        val h = hex.removePrefix("#")
        require(h.length == 6) { "Expected #RRGGBB, got $hex" }
        return FloatArray(3) { i -> h.substring(i * 2, i * 2 + 2).toInt(16) / 255f }
    }

    fun srgbToLinear(c: Float): Float =
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)

    fun hexToLinear(hex: String): FloatArray = parseSrgb(hex).map(::srgbToLinear).toFloatArray()
}
