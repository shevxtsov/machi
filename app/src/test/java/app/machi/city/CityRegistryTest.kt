package app.machi.city

import app.machi.data.weather.Coordinates
import app.machi.scene.DayPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
        assertEquals(22.0, osaka.camera.fovDeg, 0.0)
        assertEquals(0.08, osaka.camera.margin, 0.0)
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
        assertEquals(0.008, c.fog.fogDensity, 0.0)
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
