package app.machi.city

import app.machi.data.weather.Coordinates
import app.machi.scene.DayPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.jsonObject
import java.io.File

/** Runs against the real assets folder, so a broken city.json fails the build. */
class CityRegistryTest {

    private class FileAssets(private val root: File) : AssetSource {
        override fun list(dir: String) = File(root, dir).list()?.toList() ?: emptyList()
        override fun readText(path: String) = File(root, path).takeIf { it.isFile }?.readText()
    }

    private class MapAssets(private val files: Map<String, String>) : AssetSource {
        override fun list(dir: String) = files.keys.filter { it.startsWith("$dir/") }
            .map { it.removePrefix("$dir/").substringBefore('/') }.distinct()
        override fun readText(path: String) = files[path]
    }

    private val assets = File("src/main/assets")
    private val registry = CityRegistry(FileAssets(assets), language = "ru")

    @Test fun findsOsakaAndSkipsServiceFolders() {
        assertEquals(listOf("osaka"), registry.cities.map { it.id })
        val osaka = registry.resolve(null)
        assertEquals("Осака", osaka.name)
        assertEquals("Осака · Синсэкай", osaka.sceneTitle)
        assertEquals(Coordinates(34.652, 135.506), osaka.coordinates)
        assertEquals("cities/osaka/scene.glb", osaka.scenePath)
        assertEquals("cities/osaka/LICENSES.md", osaka.licensesPath)
        // A window two or three storeys up in front of the shrine, looking north-west.
        assertEquals(104.0, osaka.camera.x, 0.0)
        assertEquals(124.0, osaka.camera.z, 0.0)
        assertTrue(osaka.camera.heightM in 8.0..10.0)
        assertEquals(-24.0, osaka.camera.yawDeg, 0.0)
        assertEquals(38.0, osaka.camera.fovDeg, 0.0)
    }

    @Test fun everyPhaseHasAPresetAndItsIblExists() {
        for (city in registry.cities) {
            assertEquals(DayPhase.entries.toSet(), city.presets.keys)
            assertTrue(File(assets, city.scenePath).isFile)
            for ((phase, p) in city.presets) {
                assertTrue("$phase: ${p.ibl}", File(assets, CityRegistry.iblPath(p.ibl)).isFile)
            }
            // Night lights are part of the presets (spec: NIGHT and DUSK light windows and signs).
            assertTrue(city.presets.getValue(DayPhase.NIGHT).emissive)
            assertTrue(city.presets.getValue(DayPhase.NIGHT).bloom)
            assertTrue(city.presets.getValue(DayPhase.DUSK).emissive)
            assertFalse(city.presets.getValue(DayPhase.DAY).emissive)
            assertFalse(city.presets.getValue(DayPhase.DAY).bloom)
            assertFalse(city.presets.getValue(DayPhase.NIGHT).shadows)
        }
    }

    @Test fun weatherSettingsComeFromCityJson() {
        val c = registry.resolve(null).sceneConfig
        assertEquals(0.0, c.thresholds.snowOnC, 0.0)
        assertEquals(-5.0, c.thresholds.snowHeavyC, 0.0)
        assertEquals(2.0, c.thresholds.snowOffC, 0.0)
        assertEquals(180, c.thresholds.snowOffHoldMin)
        assertEquals(30, c.thresholds.wetHoldMin)
        assertEquals(0.01, c.fog.fogDensity, 0.0)
        assertTrue(c.fog.hazeDensity < c.fog.fogDensity)
        assertTrue(c.fog.hazeMaxOpacity < c.fog.fogMaxOpacity)
        assertEquals(app.machi.scene.Rgb.fromHex("#F4B6C8"), c.foliage.sakura)
    }

    @Test fun missingWeatherKeysFallBackToTheSpec() {
        val osaka = File(assets, "cities/osaka/city.json").readText()
        val bare = osaka.substring(0, osaka.indexOf(",\n  \"foliage\"")) + "\n}"
        val c = CityRegistry(MapAssets(mapOf("cities/osaka/city.json" to bare)), language = "ru").resolve(null).sceneConfig
        assertEquals(app.machi.scene.SceneConfig(), c)
    }

    @Test fun cameraCopiedFromThePreviewIsValidCityJson() {
        // "Скопировать в city.json" in the debug preview must paste back into city.json as is.
        val camera = registry.resolve(null).camera
        val pasted = kotlinx.serialization.json.Json.parseToJsonElement("{" + camera.toCityJson() + "}")
        val spec = CityManifest.json.decodeFromJsonElement(CameraSpec.serializer(), pasted.jsonObject.getValue("camera"))
        assertEquals(camera, spec.toSetup())
        val odd = camera.copy(x = 12.345, yawDeg = -29.96, pitchDeg = 0.04)
        assertTrue(odd.toCityJson(), odd.toCityJson().contains("\"position\": [12.3, 124]"))
        assertTrue(odd.toCityJson(), odd.toCityJson().contains("\"yawDeg\": -30,") && odd.toCityJson().contains("\"pitchDeg\": 0,"))
    }

    @Test fun cameraNeedsAPositionOnTheGround() {
        val osaka = File(assets, "cities/osaka/city.json").readText()
        val bad = osaka.replace(Regex("\"position\": \\[[^]]*]"), "\"position\": [1, 2, 3]")
        assertTrue(bad != osaka)
        assertTrue(CityRegistry(MapAssets(mapOf("cities/osaka/city.json" to bad)), language = "ru").cities.isEmpty())
    }

    @Test fun templateIsAValidManifest() {
        val m = CityManifest.parse(File(assets, "cities/_template/city.json").readText())
        assertEquals(DayPhase.entries.map { it.name }.toSet(), m.presets.keys)
    }

    @Test fun englishNamesAndFallbacks() {
        val en = CityRegistry(FileAssets(assets), language = "en").resolve(null)
        assertEquals("Osaka · Shinsekai", en.sceneTitle)
        val de = CityRegistry(FileAssets(assets), language = "de").resolve(null)
        assertEquals("Осака", de.name) // ru is the fallback
    }

    @Test fun newCityIsJustAFolder() {
        val osaka = File(assets, "cities/osaka/city.json").readText()
        val kyoto = osaka.replace("\"osaka\"", "\"kyoto\"").replace("Осака", "Киото")
        val reg = CityRegistry(
            MapAssets(
                mapOf(
                    "cities/osaka/city.json" to osaka,
                    "cities/kyoto/city.json" to kyoto,
                    "cities/broken/city.json" to "{ not json",
                    "cities/_template/city.json" to osaka,
                ),
            ),
            language = "ru",
        )
        assertEquals(listOf("kyoto", "osaka"), reg.cities.map { it.id })
        assertEquals("Киото", reg.find("kyoto")?.name)
        assertNull(reg.find("broken"))
        assertNotNull(reg.find("osaka"))
        assertEquals("kyoto", reg.resolve("nowhere").id) // first by id
        assertNull(reg.find("kyoto")?.licensesPath)
    }

    @Test fun cityWithoutAllPhasesOrWrongFolderIsSkipped() {
        val osaka = File(assets, "cities/osaka/city.json").readText()
        val noDawn = osaka.replace("\"DAWN\"", "\"DAWN_X\"")
        val reg = CityRegistry(
            MapAssets(mapOf("cities/other/city.json" to osaka, "cities/osaka/city.json" to noDawn)),
            language = "ru",
        )
        assertTrue(reg.cities.isEmpty())
    }
}
