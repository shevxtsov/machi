package app.machi.city

import android.content.res.AssetManager
import android.util.Log
import app.machi.data.weather.Coordinates
import app.machi.render.CameraSetup
import app.machi.scene.DayPhase
import app.machi.scene.FogConfig
import app.machi.scene.FoliagePalette
import app.machi.scene.GradingSpec
import app.machi.scene.Rgb
import app.machi.scene.SceneConfig
import app.machi.scene.ScenePreset
import app.machi.scene.SceneThresholds
import java.io.FileNotFoundException

/** A city ready for the app: names resolved for the UI language, presets parsed. */
data class City(
    val id: String,
    val name: String,
    /** Card panel title in Android Auto, e.g. "Осака · Синсэкай"; changes only with the city. */
    val sceneTitle: String,
    /** Asset path of the .glb. */
    val scenePath: String,
    val coordinates: Coordinates,
    val attribution: String?,
    val camera: CameraSetup,
    val presets: Map<DayPhase, ScenePreset>,
    /** Weather → scene: thresholds, foliage palette, fog (city.json `thresholds`, `foliage`, `fog`). */
    val sceneConfig: SceneConfig,
    /** Asset path of the city's LICENSES.md, if present. */
    val licensesPath: String?,
    /** Asset path of preview.png (a frame from the phone preview, shown in the city list), if present. */
    val previewPath: String? = null,
)

/** Read-only view of the asset tree, so the registry can be tested on the JVM with plain files. */
interface AssetSource {
    /** Names inside a directory (empty if there is none). */
    fun list(dir: String): List<String>

    /** File contents, or null when the file does not exist. */
    fun readText(path: String): String?
}

class AndroidAssetSource(private val assets: AssetManager) : AssetSource {
    override fun list(dir: String): List<String> = assets.list(dir)?.toList() ?: emptyList()

    override fun readText(path: String): String? = try {
        assets.open(path).bufferedReader().use { it.readText() }
    } catch (_: FileNotFoundException) {
        null
    }
}

/**
 * Finds cities in assets/cities/: every folder with a city.json is a city. Folders starting
 * with "_" are not cities (_shared holds IBL sets, _template is the starting point for a new
 * city). The code knows no city by name: adding a folder is enough.
 */
class CityRegistry(
    private val source: AssetSource,
    private val language: String = java.util.Locale.getDefault().language,
) {
    val cities: List<City> by lazy { load() }

    fun find(id: String?): City? = id?.let { wanted -> cities.firstOrNull { it.id == wanted } }

    /** The chosen city, or the first one (by id) when nothing valid is chosen. */
    fun resolve(id: String?): City = find(id) ?: cities.firstOrNull()
        ?: error("No city found in assets/$ROOT (each city needs a folder with city.json)")

    private fun load(): List<City> = source.list(ROOT)
        .filterNot { it.startsWith("_") }
        .sorted()
        .mapNotNull { folder ->
            val text = source.readText("$ROOT/$folder/$MANIFEST") ?: return@mapNotNull null
            try {
                toCity(folder, CityManifest.parse(text))
            } catch (e: Exception) {
                Log.e(TAG, "Skipping city '$folder': ${e.message}")
                null
            }
        }

    private fun toCity(folder: String, m: CityManifest): City {
        require(m.id == folder) { "id '${m.id}' does not match folder '$folder'" }
        val presets = DayPhase.entries.associateWith { phase ->
            val p = m.presets[phase.name] ?: throw IllegalArgumentException("preset ${phase.name} is missing")
            p.toPreset()
        }
        val files = source.list("$ROOT/$folder")
        return City(
            id = m.id,
            name = localized(m.name),
            sceneTitle = localized(m.scene.title),
            scenePath = "$ROOT/$folder/${m.scene.file}",
            coordinates = Coordinates(m.scene.lat, m.scene.lon),
            attribution = m.scene.attribution,
            camera = m.camera.toSetup(),
            presets = presets,
            sceneConfig = m.sceneConfig(),
            licensesPath = if (LICENSES in files) "$ROOT/$folder/$LICENSES" else null,
            previewPath = if (PREVIEW in files) "$ROOT/$folder/$PREVIEW" else null,
        )
    }

    private fun localized(values: Map<String, String>): String =
        values[language] ?: values["ru"] ?: values["en"] ?: values.values.firstOrNull() ?: ""

    companion object {
        private const val TAG = "CityRegistry"
        const val ROOT = "cities"
        const val MANIFEST = "city.json"
        const val LICENSES = "LICENSES.md"
        const val PREVIEW = "preview.png"

        /** IBL sets shared by all cities: cities/_shared/ibl/<name>_ibl.ktx. */
        fun iblPath(name: String) = "$ROOT/_shared/ibl/${name}_ibl.ktx"

        const val SHARED_LICENSES = "$ROOT/_shared/ibl/$LICENSES"
    }
}

internal fun CityManifest.sceneConfig() = SceneConfig(
    thresholds = SceneThresholds(
        snowOnC = thresholds.snowOnC,
        snowHeavyC = thresholds.snowHeavyC,
        snowOffC = thresholds.snowOffC,
        snowOffHoldMin = thresholds.snowOffHoldMin,
        wetHoldMin = thresholds.wetHoldMin,
        hazeCloudPct = thresholds.hazeCloudPct,
    ),
    foliage = FoliagePalette.fromHex(foliage),
    fog = FogConfig(fog.haze, fog.fog, fog.hazeMaxOpacity, fog.fogMaxOpacity),
)

internal fun CameraSpec.toSetup(): CameraSetup {
    require(position.size == 2) { "camera.position must be [x, z]" }
    return CameraSetup(
        x = position[0],
        z = position[1],
        heightM = heightM,
        yawDeg = yawDeg,
        pitchDeg = pitchDeg,
        fovDeg = fovDeg,
        minAspect = minAspect,
        focusM = focusM,
    )
}

internal fun PresetSpec.toPreset() = ScenePreset(
    sunAzimuthDeg = sunAzimuth,
    sunElevationDeg = sunElevation,
    sunColor = Rgb.fromHex(sunColor),
    sunLux = sunIntensity,
    ibl = ibl,
    iblIntensity = iblIntensity,
    background = Rgb.fromHex(background),
    ev100 = ev,
    emissive = emissive,
    bloom = bloom,
    shadows = shadows,
    grading = GradingSpec(grading.contrast, grading.saturation, grading.vibrance, grading.temperature, grading.tint),
    darkModeEv = darkModeEv,
)
