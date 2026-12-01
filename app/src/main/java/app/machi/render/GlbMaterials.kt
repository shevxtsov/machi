package app.machi.render

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Original material values from the glTF file; every scene change is computed from these, never accumulated. */
data class GltfMaterialInfo(
    val name: String,
    /** Linear RGBA. */
    val baseColor: List<Float>,
    val roughness: Float,
    val metallic: Float,
    /** Linear RGB (before KHR_materials_emissive_strength). */
    val emissive: List<Float>,
    val emissiveStrength: Float,
)

/** What the .glb says about its materials and which node uses which material (per primitive). */
data class GlbMaterialTable(
    val materials: Map<String, GltfMaterialInfo>,
    /** Node name → material name of each primitive of its mesh (null when a primitive has none). */
    val nodeMaterials: Map<String, List<String?>>,
)

/**
 * Reads the JSON chunk of a .glb (pure Kotlin). gltfio does not expose the source values of
 * material parameters, so the controller takes them from here.
 */
object GlbMaterials {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(glb: ByteArray): GlbMaterialTable {
        val buf = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN)
        require(glb.size >= 20 && buf.getInt(0) == GLB_MAGIC) { "not a .glb file" }
        val length = buf.getInt(12)
        require(buf.getInt(16) == CHUNK_JSON) { "first .glb chunk is not JSON" }
        return parseJson(String(glb, 20, length, Charsets.UTF_8))
    }

    fun parseJson(text: String): GlbMaterialTable {
        val root = json.parseToJsonElement(text).jsonObject
        val materials = (root["materials"] as? JsonArray).orEmpty().mapIndexed { i, el ->
            val m = el.jsonObject
            val pbr = m["pbrMetallicRoughness"] as? JsonObject
            val strength = (m["extensions"] as? JsonObject)
                ?.get("KHR_materials_emissive_strength")?.jsonObject
                ?.get("emissiveStrength")?.jsonPrimitive?.float ?: 1f
            GltfMaterialInfo(
                name = m["name"]?.jsonPrimitive?.content ?: "material_$i",
                baseColor = pbr?.get("baseColorFactor")?.floats() ?: listOf(1f, 1f, 1f, 1f),
                roughness = pbr?.get("roughnessFactor")?.jsonPrimitive?.float ?: 1f,
                metallic = pbr?.get("metallicFactor")?.jsonPrimitive?.float ?: 1f,
                emissive = m["emissiveFactor"]?.floats() ?: listOf(0f, 0f, 0f),
                emissiveStrength = strength,
            )
        }
        val meshes = (root["meshes"] as? JsonArray).orEmpty().map { mesh ->
            (mesh.jsonObject["primitives"] as? JsonArray).orEmpty().map { prim ->
                prim.jsonObject["material"]?.jsonPrimitive?.int?.let { materials.getOrNull(it)?.name }
            }
        }
        val nodeMaterials = (root["nodes"] as? JsonArray).orEmpty().mapNotNull { el ->
            val node = el.jsonObject
            val name = node["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val mesh = node["mesh"]?.jsonPrimitive?.int ?: return@mapNotNull null
            meshes.getOrNull(mesh)?.let { name to it }
        }.toMap()
        return GlbMaterialTable(materials.associateBy { it.name }, nodeMaterials)
    }

    private fun kotlinx.serialization.json.JsonElement.floats(): List<Float> = jsonArray.map { it.jsonPrimitive.float }

    private const val GLB_MAGIC = 0x46546C67
    private const val CHUNK_JSON = 0x4E4F534A
}

/** Material groups by name prefix (spec: naming conventions in Blender). */
enum class MaterialGroup(val prefix: String) {
    // Sakura first: it is also a foliage material.
    SAKURA("M_Foliage_Sakura"),
    FOLIAGE("M_Foliage"),
    GROUND("M_Ground"),
    ROAD("M_Road"),
    ROOF("M_Roof"),
    EMISSIVE("M_Emissive_"),
    WATER("M_Water"),
    SNOW("M_Snow"),
    ;

    companion object {
        fun of(materialName: String): MaterialGroup? = entries.firstOrNull { materialName.startsWith(it.prefix) }
    }
}

/** Node name conventions: snow layers shown by weather, FX boxes never drawn. */
object SceneNodes {
    const val SNOW_ROOF = "SNOW_ROOF_"
    const val SNOW_GROUND = "SNOW_GROUND_"
    const val FX = "FX_"

    fun isSnowRoof(nodeName: String?): Boolean = nodeName?.startsWith(SNOW_ROOF) == true
    fun isSnowGround(nodeName: String?): Boolean = nodeName?.startsWith(SNOW_GROUND) == true
    fun isSnow(nodeName: String?): Boolean = isSnowRoof(nodeName) || isSnowGround(nodeName)

    /** Helper volumes (FX_PRECIP_VOLUME for the M5 precipitation): never in the scene. */
    fun isFx(nodeName: String?): Boolean = nodeName?.startsWith(FX) == true
}
