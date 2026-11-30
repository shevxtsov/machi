package app.machi.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Checks the shipped Osaka test quarter against the naming conventions and budgets of the spec. */
class SceneAssetTest {

    private val bytes = File("src/main/assets/cities/osaka/scene.glb").readBytes()
    private val table = GlbMaterials.parse(bytes)

    @Test fun materialsFollowTheConventions() {
        val allowed = listOf(
            "M_Building_", "M_Roof_", "M_Ground_", "M_Road_", "M_Foliage_", "M_Emissive_Window_",
            "M_Emissive_Sign_", "M_Emissive_Lamp_", "M_Water_", "M_Base_",
        )
        for (name in table.materials.keys) {
            assertTrue(name, name == "M_Snow" || allowed.any { name.startsWith(it) })
        }
        assertTrue(table.materials.size <= 16)
        val groups = table.materials.keys.mapNotNull(MaterialGroup::of).toSet()
        assertTrue(groups.containsAll(MaterialGroup.entries))
    }

    @Test fun emissiveMaterialsGlowAndOthersDoNot() {
        for (info in table.materials.values) {
            val glows = info.emissive.any { it > 0f }
            assertEquals(info.name, info.name.startsWith("M_Emissive_"), glows)
            if (glows) assertTrue(info.emissiveStrength > 1f)
        }
    }

    @Test fun snowLayersAndBudgets() {
        val snow = table.nodeMaterials.filterKeys { it.startsWith("SNOW_") }
        assertTrue(snow.keys.any { it.startsWith("SNOW_ROOF_") })
        assertTrue(snow.keys.any { it.startsWith("SNOW_GROUND_") })
        assertTrue(snow.values.all { it == listOf("M_Snow") })
        // M_Snow only on snow nodes: otherwise snow would show without snowfall.
        assertTrue(table.nodeMaterials.filterKeys { !it.startsWith("SNOW_") }.values.none { "M_Snow" in it })
        val draws = table.nodeMaterials.values.sumOf { it.size }
        assertTrue("draws $draws", draws <= 120)
        assertTrue(bytes.size <= 15_000_000)
        assertTrue(String(bytes, 20, 4000).isNotEmpty())
    }

    @Test fun hiddenNodesInM3() {
        assertTrue(SceneNodes.hiddenInM3("SNOW_ROOF_1"))
        assertTrue(SceneNodes.hiddenInM3("SNOW_GROUND_12"))
        assertTrue(SceneNodes.hiddenInM3("FX_PRECIP_VOLUME"))
        assertTrue(!SceneNodes.hiddenInM3("N_Roof_Palette"))
        assertTrue(!SceneNodes.hiddenInM3(null))
    }

    @Test fun groupsByPrefixSakuraFirst() {
        assertEquals(MaterialGroup.SAKURA, MaterialGroup.of("M_Foliage_Sakura_Tree"))
        assertEquals(MaterialGroup.FOLIAGE, MaterialGroup.of("M_Foliage_Tree"))
        assertEquals(MaterialGroup.EMISSIVE, MaterialGroup.of("M_Emissive_Lamp_Warm"))
        assertNull(MaterialGroup.of("M_Building_Palette"))
    }

    @Test fun parsesEmissiveStrengthExtension() {
        val t = GlbMaterials.parseJson(
            """{"materials":[{"name":"M_Emissive_Sign_A","emissiveFactor":[1,0.5,0],
            "extensions":{"KHR_materials_emissive_strength":{"emissiveStrength":9}}}],
            "meshes":[{"primitives":[{"material":0}]}],"nodes":[{"name":"N","mesh":0},{"name":"FX_PRECIP_VOLUME"}]}""",
        )
        val m = t.materials.getValue("M_Emissive_Sign_A")
        assertEquals(listOf(1f, 0.5f, 0f), m.emissive)
        assertEquals(9f, m.emissiveStrength)
        assertEquals(mapOf("N" to listOf("M_Emissive_Sign_A")), t.nodeMaterials)
    }
}
