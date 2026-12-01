package app.machi.scene

import app.machi.render.Colors
import kotlin.math.pow

/** Linear RGB colour (what Filament expects). */
data class Rgb(val r: Float, val g: Float, val b: Float) {
    fun lerp(o: Rgb, t: Float) = Rgb(r + (o.r - r) * t, g + (o.g - g) * t, b + (o.b - b) * t)
    operator fun times(k: Float) = Rgb(r * k, g * k, b * k)
    fun toArray() = floatArrayOf(r, g, b)

    /** Relative luminance (Rec. 709, linear). */
    fun luminance(): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b

    /** Grey of the same luminance. */
    fun grey(): Rgb = luminance().let { Rgb(it, it, it) }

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
    /** Filament fog density per metre; 0 = no fog. Fog colour is always the background colour. */
    val fogDensity: Double = 0.0,
    /** Fog never hides more than this share of the block. */
    val fogMaxOpacity: Float = 0f,
)

/** The weather part of the sky, taken from [SceneState]. */
data class SkyState(
    val cloudiness: Float = 0f,
    val storm: Boolean = false,
    val fog: FogLevel = FogLevel.NONE,
)

/**
 * Mixes two neighbouring presets and lays the weather over them (pure, unit-tested).
 *
 * Continuous parameters (sun angles, colour and strength, IBL intensity, background, exposure,
 * emissive and bloom weights) are linear in the blend; discrete ones (IBL set, ColorGrading,
 * shadows) switch in the middle of the transition. Exposure and sun colour carry the smoothness.
 *
 * Weather: clouds weaken the sun from 1.0 to 0.35, swap the `day_clear` IBL for `day_overcast`
 * (from 50% clouds, with its intensity matched so the ambient light does not jump) and turn
 * the background greyer; a thunderstorm darkens the sky (no flashes); above 85% clouds the sun
 * casts no shadows; haze and fog add Filament fog in the background colour.
 */
object LightingMixer {
    /** Above this cloudiness the sun casts no shadows. */
    const val SHADOW_CLOUD_LIMIT = 0.85f

    /** Sun strength under a fully clouded sky (spec: 1.0 → 0.35). */
    const val OVERCAST_SUN = 0.35f

    const val CLEAR_IBL = "day_clear"
    const val OVERCAST_IBL = "day_overcast"

    /** From this cloudiness on, presets using [CLEAR_IBL] light the block with [OVERCAST_IBL]. */
    const val OVERCAST_IBL_FROM = 0.5f

    /**
     * Intensity factor for [OVERCAST_IBL] in place of [CLEAR_IBL]: the overcast HDRI is brighter
     * (SH band 0: 0.91 against 0.69), so the swap is matched to keep the ambient level.
     */
    const val OVERCAST_IBL_SCALE = 0.76

    /** Under a full overcast the ambient light grows a little, softening the scene. */
    const val CLOUD_AMBIENT_BOOST = 0.25

    /** How far the background moves to grey at 100% clouds. */
    const val CLOUD_GREY = 0.6f

    /** Background brightness in a thunderstorm. */
    const val STORM_SKY = 0.55f

    /** Every IBL set the mixer may pick for these presets (all of them are loaded with the city). */
    fun iblSets(presets: Map<DayPhase, ScenePreset>): Set<String> {
        val names = presets.values.map { it.ibl }.toMutableSet()
        if (CLEAR_IBL in names) names += OVERCAST_IBL
        return names
    }

    fun forScene(presets: Map<DayPhase, ScenePreset>, state: SceneState, fog: FogConfig): Lighting =
        mix(presets, state.blend, state.darkMode, SkyState(state.cloudiness, state.storm, state.fog), fog)

    fun mix(
        presets: Map<DayPhase, ScenePreset>,
        blend: PhaseBlend,
        darkMode: Boolean = false,
        sky: SkyState = SkyState(),
        fog: FogConfig = FogConfig(),
    ): Lighting {
        val a = presets.getValue(blend.from)
        val b = presets.getValue(blend.to)
        val t = blend.t.coerceIn(0f, 1f)
        val td = t.toDouble()
        val dominant = presets.getValue(blend.dominant)
        val clouds = sky.cloudiness.coerceIn(0f, 1f)
        val elevation = lerp(a.sunElevationDeg, b.sunElevationDeg, td)
        val darkEv = if (darkMode) lerp(a.darkModeEv, b.darkModeEv, td) else 0.0

        val overcastIbl = dominant.ibl == CLEAR_IBL && clouds >= OVERCAST_IBL_FROM
        val iblScale = (if (overcastIbl) OVERCAST_IBL_SCALE else 1.0) * (1.0 + CLOUD_AMBIENT_BOOST * clouds)

        var background = a.background.lerp(b.background, t)
        background = background.lerp(background.grey(), CLOUD_GREY * clouds)
        if (sky.storm) background *= STORM_SKY
        background *= 0.5.pow(darkEv).toFloat()

        return Lighting(
            blend = blend,
            sunAzimuthDeg = lerpAngle(a.sunAzimuthDeg, b.sunAzimuthDeg, td),
            sunElevationDeg = elevation,
            sunColor = a.sunColor.lerp(b.sunColor, t),
            sunLux = lerp(a.sunLux, b.sunLux, td) * lerp(1f, OVERCAST_SUN, clouds),
            ibl = if (overcastIbl) OVERCAST_IBL else dominant.ibl,
            iblIntensity = lerp(a.iblIntensity, b.iblIntensity, td) * iblScale,
            background = background,
            ev100 = lerp(a.ev100, b.ev100, td) + darkEv,
            emissive = lerp(a.emissive.weight, b.emissive.weight, t),
            bloom = lerp(a.bloom.weight, b.bloom.weight, t),
            shadows = dominant.shadows && clouds <= SHADOW_CLOUD_LIMIT && elevation > 0.0,
            grading = blend.dominant,
            fogDensity = when (sky.fog) {
                FogLevel.NONE -> 0.0
                FogLevel.HAZE -> fog.hazeDensity
                FogLevel.FOG -> fog.fogDensity
            },
            fogMaxOpacity = when (sky.fog) {
                FogLevel.NONE -> 0f
                FogLevel.HAZE -> fog.hazeMaxOpacity
                FogLevel.FOG -> fog.fogMaxOpacity
            },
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

/**
 * The lighting shown [t] of the way from this one to [to] (parked transitions, M5). Continuous
 * parameters are linear, angles take the short way round; the IBL set, ColorGrading and shadows
 * switch in the middle, like inside a preset blend (their intensities are matched there).
 */
fun Lighting.lerpTo(to: Lighting, t: Float): Lighting {
    if (t <= 0f) return this
    if (t >= 1f) return to
    val td = t.toDouble()
    val late = t >= 0.5f
    return Lighting(
        blend = if (late) to.blend else blend,
        sunAzimuthDeg = LightingMixer.lerpAngle(sunAzimuthDeg, to.sunAzimuthDeg, td),
        sunElevationDeg = LightingMixer.lerp(sunElevationDeg, to.sunElevationDeg, td),
        sunColor = sunColor.lerp(to.sunColor, t),
        sunLux = LightingMixer.lerp(sunLux, to.sunLux, td),
        ibl = if (late) to.ibl else ibl,
        iblIntensity = LightingMixer.lerp(iblIntensity, to.iblIntensity, td),
        background = background.lerp(to.background, t),
        ev100 = LightingMixer.lerp(ev100, to.ev100, td),
        emissive = LightingMixer.lerp(emissive, to.emissive, t),
        bloom = LightingMixer.lerp(bloom, to.bloom, t),
        shadows = if (late) to.shadows else shadows,
        grading = if (late) to.grading else grading,
        fogDensity = LightingMixer.lerp(fogDensity, to.fogDensity, td),
        fogMaxOpacity = LightingMixer.lerp(fogMaxOpacity, to.fogMaxOpacity, t),
    )
}
