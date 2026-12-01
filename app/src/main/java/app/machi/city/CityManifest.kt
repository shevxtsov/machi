package app.machi.city

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * city.json as written by hand in assets/cities/<id>/. All numbers are starting values that
 * are tuned by eye in the phone preview. Unknown keys are ignored, so later milestones can
 * add fields without breaking older builds.
 */
@Serializable
data class CityManifest(
    val id: String,
    val name: Map<String, String>,
    val scene: SceneSpec,
    val camera: CameraSpec = CameraSpec(),
    /** One preset per time-of-day phase: NIGHT, DAWN, DAY, GOLDEN, DUSK. */
    val presets: Map<String, PresetSpec>,
    val foliage: Map<String, String> = emptyMap(),
    val fog: FogSpec = FogSpec(),
    val thresholds: ThresholdsSpec = ThresholdsSpec(),
) {
    companion object {
        val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): CityManifest = json.decodeFromString(serializer(), text)
    }
}

@Serializable
data class SceneSpec(
    val title: Map<String, String>,
    /** .glb next to city.json. */
    val file: String,
    val lat: Double,
    val lon: Double,
    /** Data source credit shown in "About" (e.g. PLATEAU), if any. */
    val attribution: String? = null,
)

@Serializable
data class CameraSpec(
    val fovDeg: Double = 22.0,
    val pitchDeg: Double = 38.0,
    val yawDeg: Double = 45.0,
    val distanceM: Double = 420.0,
    val margin: Double = 0.08,
)

@Serializable
data class PresetSpec(
    val sunAzimuth: Double,
    val sunElevation: Double,
    val sunColor: String,
    /** Sun illuminance, lux. */
    val sunIntensity: Double = 100_000.0,
    /** IBL set from cities/_shared/ibl: day_clear, day_overcast, night. */
    val ibl: String,
    val iblIntensity: Double = 30_000.0,
    val background: String,
    /** Exposure value at ISO 100: higher = darker. */
    val ev: Double,
    val emissive: Boolean = false,
    val bloom: Boolean = false,
    val shadows: Boolean = true,
    val grading: GradingJson = GradingJson(),
    val darkModeEv: Double = 1.0,
)

@Serializable
data class GradingJson(
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val vibrance: Float = 1f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
)

/** Filament fog densities (per metre) and the most of the block they may hide. */
@Serializable
data class FogSpec(
    val haze: Double = 0.002,
    val fog: Double = 0.01,
    val hazeMaxOpacity: Float = 0.22f,
    val fogMaxOpacity: Float = 0.7f,
)

/** Weather → scene thresholds; see [app.machi.scene.SceneThresholds]. */
@Serializable
data class ThresholdsSpec(
    val snowOnC: Double = 0.0,
    val snowHeavyC: Double = -5.0,
    val snowOffC: Double = 2.0,
    /** How long it must stay warm without snowfall before the snow leaves (spec: 3 h). */
    val snowOffHoldMin: Int = 180,
    val wetHoldMin: Int = 30,
    /** Cloud cover above which an overcast haze appears (spec: 80%). */
    val hazeCloudPct: Int = 80,
)
