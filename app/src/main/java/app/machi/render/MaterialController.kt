package app.machi.render

import android.util.Log
import app.machi.scene.SceneState
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.gltfio.FilamentAsset

/**
 * Groups the asset's material instances by the name of their source glTF material
 * (M_Foliage*, M_Foliage_Sakura*, M_Ground*, M_Road*, M_Roof*, M_Emissive_*, M_Water*) and sets
 * their parameters from the values stored in the file ([MaterialLook]).
 *
 * Parameter names are those of gltfio's ubershader materials in Filament 1.81.0
 * (`baseColorFactor` float4, `roughnessFactor` float, `emissiveFactor` float3,
 * `emissiveStrength` float), checked with [com.google.android.filament.Material.hasParameter].
 */
class MaterialController(engine: Engine, asset: FilamentAsset, table: GlbMaterialTable) {

    private class Entry(val instance: MaterialInstance, val info: GltfMaterialInfo) {
        var applied: MaterialLook.Values? = null
        var from: MaterialLook.Values? = null
        var target: MaterialLook.Values? = null
    }

    private val groups: Map<MaterialGroup, List<Entry>>
    private var emissiveWeight = -1f

    init {
        val rm = engine.renderableManager
        val seen = HashMap<Long, Entry>()
        for (entity in asset.renderableEntities) {
            val ri = rm.getInstance(entity)
            if (ri == 0) continue
            val names = table.nodeMaterials[asset.getName(entity)] ?: continue
            for (p in 0 until rm.getPrimitiveCount(ri)) {
                val info = names.getOrNull(p)?.let { table.materials[it] } ?: continue
                val mi = rm.getMaterialInstanceAt(ri, p)
                seen.getOrPut(mi.nativeObject) { Entry(mi, info) }
            }
        }
        groups = seen.values
            .mapNotNull { e -> MaterialGroup.of(e.info.name)?.let { it to e } }
            .groupBy({ it.first }, { it.second })
        Log.i(TAG, "Material groups: " + groups.entries.joinToString { (g, l) -> "$g=${l.size}" })
    }

    fun count(group: MaterialGroup): Int = groups[group]?.size ?: 0

    /** Foliage tint, wet surfaces, icing, water ripples — at once (static frames). */
    fun apply(state: SceneState) {
        beginTransition(state)
        step(1f)
    }

    /**
     * New target values; [step] then moves every material from what it shows now towards them
     * (parked transitions, M5). Always computed from the values in the file, never accumulated.
     */
    fun beginTransition(state: SceneState) {
        for ((group, entries) in groups) {
            for (e in entries) {
                val v = MaterialLook.values(group, e.info, state) ?: continue
                e.target = v
                e.from = e.applied ?: v
            }
        }
    }

    /** [t] 0..1 of the way from the shown values to the target. Unchanged values are not pushed again. */
    fun step(t: Float) {
        for (entries in groups.values) {
            for (e in entries) {
                val target = e.target ?: continue
                val from = e.from ?: target
                val v = if (t >= 1f || from == target) target else MaterialLook.lerp(from, target, t)
                if (v == e.applied) continue
                e.applied = v
                val m = e.instance.material
                if (m.hasParameter(BASE_COLOR_FACTOR)) {
                    val c = v.baseColor
                    e.instance.setParameter(BASE_COLOR_FACTOR, c[0], c[1], c[2], c[3])
                }
                if (m.hasParameter(ROUGHNESS_FACTOR)) e.instance.setParameter(ROUGHNESS_FACTOR, v.roughness)
            }
        }
    }

    /** Windows, signs and lamps: 0 = off (day), 1 = as authored (night). */
    fun setEmissive(weight: Float) {
        val w = weight.coerceIn(0f, 1f)
        if (w == emissiveWeight) return
        emissiveWeight = w
        for (e in groups[MaterialGroup.EMISSIVE].orEmpty()) {
            if (!e.instance.material.hasParameter(EMISSIVE_FACTOR)) continue
            val c = e.info.emissive
            e.instance.setParameter(EMISSIVE_FACTOR, c[0] * w, c[1] * w, c[2] * w)
        }
    }

    private companion object {
        const val TAG = "MaterialController"
        const val BASE_COLOR_FACTOR = "baseColorFactor"
        const val ROUGHNESS_FACTOR = "roughnessFactor"
        const val EMISSIVE_FACTOR = "emissiveFactor"
    }
}
