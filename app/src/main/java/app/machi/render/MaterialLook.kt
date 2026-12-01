package app.machi.render

import app.machi.scene.Precip
import app.machi.scene.Rgb
import app.machi.scene.SceneState

/**
 * Material parameters for a [SceneState], always computed from the values stored in the
 * .glb ([GltfMaterialInfo]) — never from what was applied before, so nothing accumulates.
 * Pure, unit-tested; [MaterialController] only pushes the numbers into Filament.
 *
 * - M_Foliage*: `baseColorFactor` = the season tint (the leaves themselves are light grey);
 *   M_Foliage_Sakura*: pink in the sakura window, otherwise the same tint;
 * - M_Ground*, M_Road*, M_Roof*: wet → roughness × 0.4 (not below 0.15), colour × 0.8;
 *   icing adds a light white-blue tint to the roads;
 * - M_Water*: while it rains the surface ripples (rougher, softer reflections).
 */
object MaterialLook {
    const val WET_ROUGHNESS = 0.4f
    const val WET_MIN_ROUGHNESS = 0.15f
    const val WET_DARKEN = 0.8f

    /** Icing on the roads: [ICE] mixed into the wet colour by this much. */
    const val ICE_MIX = 0.4f

    /** White-blue of rime, as a multiplier (a little above 1: frost is lighter than wet asphalt). */
    val ICE = Rgb(1.0f, 1.12f, 1.3f)

    /** Water roughness while it rains. */
    const val RAIN_WATER_ROUGHNESS = 0.32f

    data class Values(val baseColor: List<Float>, val roughness: Float)

    /** Null for groups the weather does not touch (emissive, snow): they keep their own values. */
    fun values(group: MaterialGroup, info: GltfMaterialInfo, s: SceneState): Values? = when (group) {
        MaterialGroup.FOLIAGE -> tinted(info, s.foliageTint)
        MaterialGroup.SAKURA -> tinted(info, s.sakuraTint)
        MaterialGroup.GROUND, MaterialGroup.ROOF -> wet(info, s.wetness, ice = false)
        MaterialGroup.ROAD -> wet(info, s.wetness, ice = s.icing)
        MaterialGroup.WATER -> Values(
            info.baseColor,
            if (s.precipitation == Precip.RAIN) maxOf(info.roughness, RAIN_WATER_ROUGHNESS) else info.roughness,
        )
        MaterialGroup.EMISSIVE, MaterialGroup.SNOW -> null
    }

    /** [t] of the way from [a] to [b] (parked transitions). */
    fun lerp(a: Values, b: Values, t: Float): Values = Values(
        a.baseColor.indices.map { i -> lerp(a.baseColor[i], b.baseColor.getOrElse(i) { a.baseColor[i] }, t) },
        lerp(a.roughness, b.roughness, t),
    )

    fun wetRoughness(original: Float, wetness: Float): Float {
        val w = wetness.coerceIn(0f, 1f)
        if (w == 0f) return original
        val wet = original * lerp(1f, WET_ROUGHNESS, w)
        // "Not below 0.15" — but never rougher than the dry material either.
        return maxOf(wet, minOf(original, WET_MIN_ROUGHNESS))
    }

    private fun tinted(info: GltfMaterialInfo, tint: Rgb) =
        Values(listOf(tint.r, tint.g, tint.b, info.baseColor.getOrElse(3) { 1f }), info.roughness)

    private fun wet(info: GltfMaterialInfo, wetness: Float, ice: Boolean): Values {
        val w = wetness.coerceIn(0f, 1f)
        val k = lerp(1f, WET_DARKEN, w)
        val tint = if (ice) Rgb(1f, 1f, 1f).lerp(ICE, ICE_MIX) else Rgb(1f, 1f, 1f)
        val c = info.baseColor
        return Values(
            listOf(c[0] * k * tint.r, c[1] * k * tint.g, c[2] * k * tint.b, c.getOrElse(3) { 1f }),
            wetRoughness(info.roughness, w),
        )
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
