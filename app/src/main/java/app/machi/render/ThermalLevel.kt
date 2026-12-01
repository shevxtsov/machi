package app.machi.render

/**
 * Quality levels of the [ThermalGovernor] (spec: "Производительность и нагрев"):
 * NORMAL — everything per the post-processing table; WARM — animation at 20 fps, no bloom,
 * FXAA instead of MSAA, dynamic resolution 0.5–0.8; HOT — static frames only, at 0.75
 * resolution; BATTERY — not charging and below 20 %: static frames only.
 */
enum class ThermalLevel(
    /** Higher = more restrictive. HOT also lowers the resolution, so it ranks above BATTERY. */
    val severity: Int,
) {
    NORMAL(0),
    WARM(1),
    HOT(3),
    BATTERY(2),
}
