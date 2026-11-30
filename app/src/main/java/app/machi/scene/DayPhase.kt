package app.machi.scene

/** Time-of-day phases. Windows are counted from today's sunrise and sunset (see [TimeOfDay]). */
enum class DayPhase { NIGHT, DAWN, DAY, GOLDEN, DUSK }

/**
 * Where the day is now: the phase window we are in ([phase]) and the mix of presets to draw:
 * parameters go linearly from preset [from] to preset [to] as [t] goes from 0 to 1.
 * Outside transitions [from] == [to] and [t] == 0.
 */
data class PhaseBlend(
    val phase: DayPhase,
    val from: DayPhase,
    val to: DayPhase,
    val t: Float,
) {
    val inTransition: Boolean get() = from != to

    /** The preset whose discrete settings (ColorGrading, IBL, shadows) apply: they switch mid-transition. */
    val dominant: DayPhase get() = if (inTransition && t >= 0.5f) to else from

    companion object {
        fun pure(phase: DayPhase) = PhaseBlend(phase, phase, phase, 0f)
    }
}
