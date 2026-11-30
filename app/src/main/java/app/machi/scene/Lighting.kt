package app.machi.scene

import app.machi.render.Colors
import kotlin.math.pow

/** Linear RGB colour (what Filament expects). */
data class Rgb(val r: Float, val g: Float, val b: Float) {
    fun lerp(o: Rgb, t: Float) = Rgb(r + (o.r - r) * t, g + (o.g - g) * t, b + (o.b - b) * t)
    operator fun times(k: Float) = Rgb(r * k, g * k, b * k)
    fun toArray() = floatArrayOf(r, g, b)

    companion object {
        /** "#RRGGBB" as written in city.json (sRGB) → linear. */
        fun fromHex(hex: String): Rgb = Colors.hexToLinear(hex).let { Rgb(it[0], it[1], it[2]) }
    }
}

/** Colour grading of a preset (Filament ColorGrading on top of the AgX tone mapper). */
data class GradingSpec(
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val vibrance: Float = 1f,
    /** White balance, −1..1: warmer above zero. */
    val temperature: Float = 0f,
    /** White balance, −1..1: magenta above zero. */
    val tint: Float = 0f,
)

/** One time-of-day preset from city.json, with colours already parsed. */
data class ScenePreset(
    val sunAzimuthDeg: Double,
    val sunElevationDeg: Double,
    val sunColor: Rgb,
    val sunLux: Double,
    val ibl: String,
    val iblIntensity: Double,
    val background: Rgb,
    val ev100: Double,
    val emissive: Boolean,
    val bloom: Boolean,
    val shadows: Boolean,
    val grading: GradingSpec,
    /** Exposure reduction when the host uses its dark theme (by day 1 EV, at night none). */
    val darkModeEv: Double,
)

/** Everything the renderer needs to light one static frame. Pure data, compared to skip redundant frames. */
data class Lighting(
    val blend: PhaseBlend,
    val sunAzimuthDeg: Double,
    val sunElevationDeg: Double,
    val sunColor: Rgb,
    val sunLux: Double,
    /** IBL set name: day_clear, day_overcast or night (switches mid-transition). */
    val ibl: String,
    val iblIntensity: Double,
    /** Final background colour, linear (dark-mode dimming applied). */
    val background: Rgb,
    /** Final exposure (dark-mode offset applied). Higher EV100 = darker picture. */
    val ev100: Double,
    /** Emissive windows, signs and lamps: 0 = off, 1 = full. */
    val emissive: Float,
    /** Bloom weight 0..1; the renderer multiplies it by the bloom strength. */
    val bloom: Float,
    val shadows: Boolean,
    /** Preset whose ColorGrading is active (one ColorGrading per preset, switched mid-transition). */
    val grading: DayPhase,
)

/**
 * Mixes two neighbouring presets (pure, unit-tested).
 *
 * Continuous parameters (sun angles, colour and strength, IBL intensity, background, exposure,
 * emissive and bloom weights) are linear in the blend; discrete ones (IBL set, ColorGrading,
 * shadows) switch in the middle of the transition. Exposure and sun colour carry the smoothness.
 */
object LightingMixer {
    /** Above this cloud cover the sun casts no shadows. */
    const val SHADOW_CLOUD_LIMIT = 85

    fun mix(
        presets: Map<DayPhase, ScenePreset>,
        blend: PhaseBlend,
        cloudCover: Int? = null,
        darkMode: Boolean = false,
    ): Lighting {
        val a = presets.getValue(blend.from)
        val b = presets.getValue(blend.to)
        val t = blend.t.coerceIn(0f, 1f)
        val td = t.toDouble()
        val dominant = presets.getValue(blend.dominant)
        val elevation = lerp(a.sunElevationDeg, b.sunElevationDeg, td)
        val darkEv = if (darkMode) lerp(a.darkModeEv, b.darkModeEv, td) else 0.0
        val overcast = (cloudCover ?: 0) > SHADOW_CLOUD_LIMIT
        return Lighting(
            blend = blend,
            sunAzimuthDeg = lerpAngle(a.sunAzimuthDeg, b.sunAzimuthDeg, td),
            sunElevationDeg = elevation,
            sunColor = a.sunColor.lerp(b.sunColor, t),
            sunLux = lerp(a.sunLux, b.sunLux, td),
            ibl = dominant.ibl,
            iblIntensity = lerp(a.iblIntensity, b.iblIntensity, td),
            background = a.background.lerp(b.background, t) * 0.5.pow(darkEv).toFloat(),
            ev100 = lerp(a.ev100, b.ev100, td) + darkEv,
            emissive = lerp(a.emissive.weight, b.emissive.weight, t),
            bloom = lerp(a.bloom.weight, b.bloom.weight, t),
            shadows = dominant.shadows && !overcast && elevation > 0.0,
            grading = blend.dominant,
        )
    }

    fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /** Shortest way round the circle, result in [0, 360). */
    fun lerpAngle(a: Double, b: Double, t: Double): Double {
        val d = ((b - a) % 360.0 + 540.0) % 360.0 - 180.0
        return ((a + d * t) % 360.0 + 360.0) % 360.0
    }

    private val Boolean.weight: Float get() = if (this) 1f else 0f
}
