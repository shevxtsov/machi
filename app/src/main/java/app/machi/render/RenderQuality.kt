package app.machi.render

/**
 * Post-processing for a frame mode and thermal level (spec: "Постобработка" and
 * "ThermalGovernor"). Pure; [SceneRenderer] pushes it into the Filament View.
 *
 * | | static | animated |
 * |---|---|---|
 * | anti-aliasing | MSAA ×4 (HOT: FXAA) | FXAA |
 * | depth of field | on, if the city's camera sets `focusM` | off (faded out over 3 s) |
 * | bloom (night) | full resolution | reduced resolution; WARM: none |
 * | dynamic resolution | off (HOT: fixed 0.75) | 0.6–1.0; WARM: 0.5–0.8 |
 *
 * The animation uses FXAA, not the spec's MSAA ×4: with MSAA the rain streaks in front of the
 * buildings left dark, colour-fringed specks (seen once the camera came close; FXAA has none).
 * WARM affects only the animation: static frames are rare, so they keep the static quality.
 * HOT and BATTERY never animate; HOT renders its static frames at 0.75 with FXAA.
 */
data class RenderQuality(
    val msaa: Boolean,
    val fxaa: Boolean,
    val depthOfField: Boolean,
    /** Bloom allowed at all (the night preset still decides whether it is on). */
    val bloom: Boolean,
    /** Height of the first bloom buffer, px (Filament's default is 384). */
    val bloomResolution: Int,
    val dynamicResolution: Boolean,
    val minScale: Float,
    val maxScale: Float,
) {
    companion object {
        const val BLOOM_FULL = 384
        const val BLOOM_REDUCED = 192
        const val HOT_SCALE = 0.75f

        fun of(mode: FrameMode, level: ThermalLevel): RenderQuality = when {
            mode == FrameMode.ANIMATED && level == ThermalLevel.WARM -> RenderQuality(
                msaa = false, fxaa = true, depthOfField = false, bloom = false, bloomResolution = BLOOM_REDUCED,
                dynamicResolution = true, minScale = 0.5f, maxScale = 0.8f,
            )
            mode == FrameMode.ANIMATED -> RenderQuality(
                msaa = false, fxaa = true, depthOfField = false, bloom = true, bloomResolution = BLOOM_REDUCED,
                dynamicResolution = true, minScale = 0.6f, maxScale = 1.0f,
            )
            level == ThermalLevel.HOT -> RenderQuality(
                msaa = false, fxaa = true, depthOfField = true, bloom = true, bloomResolution = BLOOM_FULL,
                dynamicResolution = true, minScale = HOT_SCALE, maxScale = HOT_SCALE,
            )
            else -> RenderQuality(
                msaa = true, fxaa = false, depthOfField = true, bloom = true, bloomResolution = BLOOM_FULL,
                dynamicResolution = false, minScale = 1f, maxScale = 1f,
            )
        }
    }
}
