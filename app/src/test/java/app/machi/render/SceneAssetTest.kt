package app.machi.render

import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun nodeConventions() {
        assertTrue(SceneNodes.isSnowRoof("SNOW_ROOF_1"))
        assertTrue(SceneNodes.isSnowGround("SNOW_GROUND_12"))
        assertTrue(SceneNodes.isSnow("SNOW_GROUND_12"))
        assertTrue(SceneNodes.isFx("FX_PRECIP_VOLUME"))
        assertFalse(SceneNodes.isSnow("N_Roof_Palette"))
        assertFalse(SceneNodes.isSnow(null))
        assertFalse(SceneNodes.isFx(null))
    }

    @Test fun heavySnowCoversTheLots() {
        // M4: SNOW_GROUND_* must read as "snow everywhere" from the camera: a sheet over the lots
        // of every block left on the tile plus banks along the kerbs (see make_test_scene.py snow_cover()).
        val json = String(bytes, 20, java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(12))
        val root = kotlinx.serialization.json.Json.parseToJsonElement(json).jsonObject
        val nodes = root.getValue("nodes").jsonArray.map { it.jsonObject }
        val accessors = root.getValue("accessors").jsonArray.map { it.jsonObject }
        val meshes = root.getValue("meshes").jsonArray.map { it.jsonObject }
        var area = 0.0
        for (n in nodes) {
            val name = n["name"]!!.jsonPrimitive.content
            if (!name.startsWith("SNOW_GROUND_")) continue
            val mesh = meshes[n["mesh"]!!.jsonPrimitive.int]
            val pos = mesh.getValue("primitives").jsonArray[0].jsonObject.getValue("attributes").jsonObject.getValue("POSITION").jsonPrimitive.int
            val min = accessors[pos].getValue("min").jsonArray.map { it.jsonPrimitive.double }
            val max = accessors[pos].getValue("max").jsonArray.map { it.jsonPrimitive.double }
            area += (max[0] - min[0]) * (max[2] - min[2])
        }
        // The tile is cut to what the camera sees (~32 000 m², about 24 000 m² of it lots and sidewalks).
        assertTrue("snow footprint $area m²", area > 20_000.0)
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

    @Test fun precipitationVolumeAndFoliageColoursForM5() {
        // FX_PRECIP_VOLUME: a node without a mesh, a unit cube scaled to half extents over the block.
        val json = String(bytes, 20, java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(12))
        val root = kotlinx.serialization.json.Json.parseToJsonElement(json).jsonObject
        val fx = root.getValue("nodes").jsonArray.map { it.jsonObject }
            .single { it["name"]!!.jsonPrimitive.content == SceneNodes.FX_PRECIP_VOLUME }
        assertNull(fx["mesh"])
        val scale = fx.getValue("scale").jsonArray.map { it.jsonPrimitive.double }
        val t = fx.getValue("translation").jsonArray.map { it.jsonPrimitive.double }
        // The ~120 m in front of the street-level camera, turned about Y only (rain stays vertical).
        assertTrue("in front of the camera", scale[0] >= 30 && scale[2] >= 40)
        assertTrue("from the ground up", t[1] - scale[1] <= 0.5 && t[1] + scale[1] >= 25)
        val q = fx.getValue("rotation").jsonArray.map { it.jsonPrimitive.double }
        assertEquals(0.0, q[0], 1e-9)
        assertEquals(0.0, q[2], 1e-9)
        assertEquals(1.0, q[1] * q[1] + q[3] * q[3], 1e-6)
        // The camera of city.json looks through it: the box contains a point 40 m along the view.
        val camera = app.machi.city.CityManifest.parse(File("src/main/assets/cities/osaka/city.json").readText()).camera
        val yaw = Math.toRadians(camera.yawDeg)
        val px = camera.position[0] + Math.sin(yaw) * 40 - t[0]
        val pz = camera.position[1] - Math.cos(yaw) * 40 - t[2]
        val a = 2 * Math.atan2(q[1], q[3])
        val lx = Math.cos(a) * px - Math.sin(a) * pz
        val lz = Math.sin(a) * px + Math.cos(a) * pz
        assertTrue("($lx, $lz)", Math.abs(lx) <= scale[0] && Math.abs(lz) <= scale[2])
        // The foliage material multiplies vertex colours (baked AO) only where COLOR_0 exists.
        val foliage = table.nodeMaterials.filterValues { names -> names.any { it?.startsWith("M_Foliage") == true } }
        assertTrue(foliage.isNotEmpty())
        for (node in foliage.keys) assertEquals(node, listOf(true), table.nodeVertexColors[node])
    }

    @Test fun vertexColoursPerPrimitive() {
        val t = GlbMaterials.parseJson(
            """{"materials":[{"name":"M_Foliage_A"}],
            "meshes":[{"primitives":[{"material":0,"attributes":{"POSITION":0,"COLOR_0":1}},{"material":0,"attributes":{"POSITION":0}}]}],
            "nodes":[{"name":"N","mesh":0}]}""",
        )
        assertEquals(mapOf("N" to listOf(true, false)), t.nodeVertexColors)
    }

    @Test fun testCityIsTheSameBlockInAnotherPalette() {
        // M6: the debug-only second city is generated with `--palette sapporo` from the same seed:
        // the same nodes, materials and snow layers (so everything the app looks for is there), other colours.
        val other = File("src/debug/assets/cities/sapporo/scene.glb").readBytes()
        val t = GlbMaterials.parse(other)
        assertEquals(table.nodeMaterials, t.nodeMaterials)
        assertEquals(table.nodeVertexColors, t.nodeVertexColors)
        assertEquals(table.materials.keys, t.materials.keys)
        for ((name, info) in table.materials) {
            val o = t.materials.getValue(name)
            assertEquals(name, info.emissive, o.emissive)
            assertEquals(name, info.roughness, o.roughness)
        }
        assertTrue(table.materials.getValue("M_Water_Canal").baseColor != t.materials.getValue("M_Water_Canal").baseColor)
        assertFalse("vertex colours differ", bytes.contentEquals(other))
        assertTrue(other.size <= 15_000_000)
    }
}
