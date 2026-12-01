package app.machi.render

import app.machi.scene.FogLevel
import app.machi.scene.PhaseBlend
import app.machi.scene.DayPhase
import app.machi.scene.Precip
import app.machi.scene.Rgb
import app.machi.scene.SceneState
import app.machi.scene.Season
import app.machi.scene.SnowLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaterialLookTest {

    private fun info(name: String, color: List<Float> = listOf(1f, 1f, 1f, 1f), roughness: Float = 0.75f) =
        GltfMaterialInfo(name, color, roughness, 0f, listOf(0f, 0f, 0f), 1f)

    private val dry = SceneState(
        blend = PhaseBlend.pure(DayPhase.DAY), season = Season.SUMMER,
        foliageTint = Rgb(0.1f, 0.3f, 0.05f), sakura = false, sakuraTint = Rgb(0.1f, 0.3f, 0.05f), frost = false,
        snow = SnowLevel.NONE, wetness = 0f, icing = false, fog = FogLevel.NONE, cloudiness = 0f,
        precipitation = Precip.NONE, storm = false, emissiveOn = false, darkMode = false,
    )
    private val wet = dry.copy(wetness = 1f, precipitation = Precip.RAIN)

    @Test fun wetGroundRoadsAndRoofs() {
        for (group in listOf(MaterialGroup.GROUND, MaterialGroup.ROAD, MaterialGroup.ROOF)) {
            val v = MaterialLook.values(group, info("M_x", listOf(1f, 0.5f, 0.25f, 1f), 0.75f), wet)!!
            val expected = listOf(0.8f, 0.4f, 0.2f, 1f)
            for (k in 0..3) assertEquals(expected[k], v.baseColor[k], 1e-6f)
            assertEquals(0.3f, v.roughness, 1e-6f)
        }
    }

    @Test fun wetRoughnessNeverBelowPointFifteenNorAboveDry() {
        assertEquals(0.3f, MaterialLook.wetRoughness(0.75f, 1f), 1e-6f)
        assertEquals(0.15f, MaterialLook.wetRoughness(0.3f, 1f), 1e-6f) // 0.12 → 0.15
        assertEquals(0.1f, MaterialLook.wetRoughness(0.1f, 1f), 1e-6f) // already glossy: unchanged
        assertEquals(0.75f, MaterialLook.wetRoughness(0.75f, 0f), 0f)
    }

    @Test fun dryAgainGivesBackTheFileValuesExactly() {
        val i = info("M_Road_Asphalt", listOf(0.9f, 0.9f, 0.9f, 1f), 0.75f)
        MaterialLook.values(MaterialGroup.ROAD, i, wet)
        val back = MaterialLook.values(MaterialGroup.ROAD, i, dry)!!
        assertEquals(i.baseColor, back.baseColor)
        assertEquals(i.roughness, back.roughness)
    }

    @Test fun foliageTakesTheTintAndKeepsAlpha() {
        val v = MaterialLook.values(MaterialGroup.FOLIAGE, info("M_Foliage_Tree", listOf(0.3f, 0.5f, 0.2f, 0.9f)), dry)!!
        assertEquals(listOf(0.1f, 0.3f, 0.05f, 0.9f), v.baseColor)
        val pink = dry.copy(sakura = true, sakuraTint = Rgb(0.9f, 0.45f, 0.55f))
        assertEquals(listOf(0.9f, 0.45f, 0.55f, 1f), MaterialLook.values(MaterialGroup.SAKURA, info("M_Foliage_Sakura_Tree"), pink)!!.baseColor)
    }

    @Test fun icingTintsOnlyTheRoadsWhiteBlue() {
        val icy = wet.copy(icing = true)
        val road = MaterialLook.values(MaterialGroup.ROAD, info("M_Road_Asphalt"), icy)!!.baseColor
        val wetRoad = MaterialLook.values(MaterialGroup.ROAD, info("M_Road_Asphalt"), wet)!!.baseColor
        assertTrue(road[2] > road[0]) // bluish
        assertTrue(road[0] >= wetRoad[0] && road[2] > wetRoad[2]) // lighter than plain wet
        val ground = MaterialLook.values(MaterialGroup.GROUND, info("M_Ground_Paving"), icy)!!.baseColor
        assertEquals(ground[0], ground[2], 1e-6f)
    }

    @Test fun waterRipplesWhileItRains() {
        val water = info("M_Water_Canal", roughness = 0.08f)
        assertEquals(0.08f, MaterialLook.values(MaterialGroup.WATER, water, dry)!!.roughness)
        assertEquals(MaterialLook.RAIN_WATER_ROUGHNESS, MaterialLook.values(MaterialGroup.WATER, water, wet)!!.roughness)
        // Held wetness after the rain does not ripple the water.
        assertEquals(0.08f, MaterialLook.values(MaterialGroup.WATER, water, wet.copy(precipitation = Precip.NONE))!!.roughness)
    }

    @Test fun emissiveAndSnowAreLeftAlone() {
        assertNull(MaterialLook.values(MaterialGroup.EMISSIVE, info("M_Emissive_Sign_Pink"), wet))
        assertNull(MaterialLook.values(MaterialGroup.SNOW, info("M_Snow"), wet))
    }
}
