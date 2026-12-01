package app.machi.scene

/** Snow layers in the scene: none, SNOW_ROOF_* only, or SNOW_ROOF_* plus SNOW_GROUND_*. */
enum class SnowLevel { NONE, LIGHT, HEAVY }

/** Filament fog: none, a light haze (overcast) or real fog (WMO 45/48). */
enum class FogLevel { NONE, HAZE, FOG }

/** What falls from the sky (particles while parked, M5). */
enum class Precip { NONE, RAIN, SNOW }

/**
 * How the scene should look right now (spec: "Погода → сцена"). Pure data built by
 * [SceneStateMapper]; the renderer draws a new static frame only when it changes.
 *
 * The spec's `phase` / `phaseBlend` are [phase] and [phaseBlend]; the whole [blend] is kept
 * because the lighting mixes two neighbouring presets.
 */
data class SceneState(
    val blend: PhaseBlend,
    val season: Season,
    /** Ordinary foliage (M_Foliage*), linear RGB, frost included. */
    val foliageTint: Rgb,
    /** Sakura window (25.03–15.04 in the north). */
    val sakura: Boolean,
    /** M_Foliage_Sakura*: pink in the window, otherwise the same as [foliageTint]. */
    val sakuraTint: Rgb,
    /** Frost on the trees (T ≤ 0 °C): 25% pale grey-blue in both tints. */
    val frost: Boolean,
    val snow: SnowLevel,
    /** 0..1: wet ground, roads and roofs (held 30 min after the rain). */
    val wetness: Float,
    /** Freezing drizzle or rain (WMO 56/57/66/67): wet look plus a white-blue tint on the roads. */
    val icing: Boolean,
    val fog: FogLevel,
    /** 0..1 from cloud_cover. */
    val cloudiness: Float,
    val precipitation: Precip,
    /** Thunderstorm: like rain with a darker sky. Never any flashes. */
    val storm: Boolean,
    /** Windows, signs and lamps (night and dusk). */
    val emissiveOn: Boolean,
    val darkMode: Boolean,
) {
    val phase: DayPhase get() = blend.phase
    val phaseBlend: Float get() = blend.t
}

/** One static frame: the abstract state and the lighting derived from it and the presets. */
data class SceneFrame(val state: SceneState, val lighting: Lighting)

/**
 * What counts as "the weather changed" for the live mode: a change ends the 10-minute pause.
 * Small drifts (cloud cover by a few per cent, the time of day) do not count.
 */
data class WeatherKey(
    val precipitation: Precip,
    val snow: SnowLevel,
    val fog: FogLevel,
    val storm: Boolean,
    val wet: Boolean,
    val icing: Boolean,
)

val SceneState.weatherKey: WeatherKey
    get() = WeatherKey(precipitation, snow, fog, storm, wetness > 0.5f, icing)
