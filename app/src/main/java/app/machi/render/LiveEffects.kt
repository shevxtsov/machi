package app.machi.render

import android.util.Log
import app.machi.scene.Precip
import app.machi.scene.SnowLevel
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.VertexBuffer
import com.google.android.filament.gltfio.FilamentAsset
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Machi's own materials (M5), compiled by matc 1.81.0 from the `.mat` sources in `tools/filament/materials`
 * into `.filamat` files in `assets/materials`. Created once per renderer, like ColorGrading and IBL:
 * nothing is allocated while frames are drawn.
 */
class CustomMaterials(private val engine: Engine) {
    var foliage: Material? = null
        private set
    var precipitation: Material? = null
        private set
    var snow: Material? = null
        private set

    val loaded: Boolean get() = foliage != null || precipitation != null || snow != null

    fun create(files: Map<String, ByteArray>) {
        foliage = foliage ?: files[FOLIAGE]?.let { build(FOLIAGE, it) }
        precipitation = precipitation ?: files[PRECIPITATION]?.let { build(PRECIPITATION, it) }
        snow = snow ?: files[SNOW]?.let { build(SNOW, it) }
        // Particles and snow appear only later (the car stops, it gets cold): compile their shaders
        // now, so that frame does not stall on a shader compile.
        for (m in listOfNotNull(precipitation, snow)) {
            m.compile(Material.CompilerPriorityQueue.LOW, Material.UserVariantFilterBit.ALL, null, null)
        }
    }

    private fun build(path: String, bytes: ByteArray): Material? = try {
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buffer.put(bytes).flip()
        Material.Builder().payload(buffer, bytes.size).build(engine)
    } catch (e: Exception) {
        // A .filamat of another Filament version is refused: the scene keeps working without it.
        Log.e(TAG, "Cannot load $path (built by matc of another version?)", e)
        null
    }

    fun destroy() {
        foliage?.let(engine::destroyMaterial)
        precipitation?.let(engine::destroyMaterial)
        snow?.let(engine::destroyMaterial)
        foliage = null
        precipitation = null
        snow = null
    }

    companion object {
        private const val TAG = "CustomMaterials"
        const val FOLIAGE = "materials/foliage.filamat"
        const val PRECIPITATION = "materials/precipitation.filamat"
        const val SNOW = "materials/snow.filamat"
        val FILES = listOf(FOLIAGE, PRECIPITATION, SNOW)
    }
}

/**
 * Puts the foliage material in place of gltfio's on every M_Foliage* primitive (sakura
 * included). It takes the same `baseColorFactor` / `roughnessFactor` parameters, so the M4
 * tint (season, sakura, frost) is applied by [MaterialController] exactly as before; on top of
 * that it can sway, which is used only while animated.
 */
class FoliageMaterials(private val engine: Engine, private val material: Material) {
    private val instances = ArrayList<MaterialInstance>()
    private var sway = -1f

    val count: Int get() = instances.size

    /** Call before [MaterialController] is built, so it collects these instances. */
    fun install(asset: FilamentAsset, table: GlbMaterialTable) {
        val rm = engine.renderableManager
        val byOriginal = HashMap<Long, MaterialInstance>()
        for (entity in asset.renderableEntities) {
            val ri = rm.getInstance(entity)
            if (ri == 0) continue
            val node = asset.getName(entity)
            val names = table.nodeMaterials[node] ?: continue
            val colors = table.nodeVertexColors[node].orEmpty()
            for (p in 0 until rm.getPrimitiveCount(ri)) {
                val name = names.getOrNull(p) ?: continue
                val group = MaterialGroup.of(name)
                if (group != MaterialGroup.FOLIAGE && group != MaterialGroup.SAKURA) continue
                val info = table.materials[name] ?: continue
                val hasColor = colors.getOrElse(p) { false }
                val original = rm.getMaterialInstanceAt(ri, p)
                val key = original.nativeObject * 2 + if (hasColor) 1 else 0
                val mi = byOriginal.getOrPut(key) { create(info, hasColor) }
                rm.setMaterialInstanceAt(ri, p, mi)
            }
        }
        sway = -1f
        Log.i(TAG, "Foliage material on ${instances.size} instance(s)")
    }

    private fun create(info: GltfMaterialInfo, hasColor: Boolean): MaterialInstance {
        val mi = material.createInstance()
        val c = info.baseColor
        mi.setParameter("baseColorFactor", c[0], c[1], c[2], c.getOrElse(3) { 1f })
        mi.setParameter("roughnessFactor", info.roughness)
        mi.setParameter("metallicFactor", info.metallic)
        mi.setParameter("vertexColor", if (hasColor) 1f else 0f)
        mi.setParameter("sway", 0f)
        mi.setParameter("swayMeters", SWAY_METERS)
        mi.setParameter("time", 0f)
        instances += mi
        return mi
    }

    /** [sway] 0 = at rest (static frames), 1 = full sway; [time] is the wrapped animation clock. */
    fun setMotion(time: Float, sway: Float) {
        if (sway == 0f && this.sway == 0f) return
        for (mi in instances) {
            mi.setParameter("time", time)
            if (sway != this.sway) mi.setParameter("sway", sway)
        }
        this.sway = sway
    }

    /** After the asset that used them is destroyed. */
    fun clear() {
        instances.forEach(engine::destroyMaterialInstance)
        instances.clear()
    }

    companion object {
        private const val TAG = "FoliageMaterials"

        /**
         * Largest offset of the crown tops, metres ("лёгкое покачивание"): the trees of the shrine
         * are 25–45 m from the camera, where 0.15 m is about 4 px on a 1280×720 car screen.
         */
        const val SWAY_METERS = 0.15f
    }
}

/**
 * Rain and snow: one renderable, one draw call, [PrecipMesh] quads inside FX_PRECIP_VOLUME
 * (the renderable's transform maps the unit cube onto the volume). Added to the scene only
 * while animated and while it rains or snows.
 */
class PrecipitationLayer(private val engine: Engine, material: Material, mesh: PrecipMesh = PrecipMesh.build()) {
    val entity: Int = EntityManager.get().create()
    private val vertexBuffer: VertexBuffer
    private val indexBuffer: IndexBuffer
    private val instance: MaterialInstance = material.createInstance()
    private var inScene = false
    var hasVolume = false
        private set

    init {
        vertexBuffer = VertexBuffer.Builder()
            .bufferCount(3)
            .vertexCount(mesh.vertexCount)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
            .attribute(VertexBuffer.VertexAttribute.UV0, 1, VertexBuffer.AttributeType.FLOAT2, 0, 8)
            .attribute(VertexBuffer.VertexAttribute.CUSTOM0, 2, VertexBuffer.AttributeType.FLOAT4, 0, 16)
            .build(engine)
        vertexBuffer.setBufferAt(engine, 0, floats(mesh.positions))
        vertexBuffer.setBufferAt(engine, 1, floats(mesh.corners))
        vertexBuffer.setBufferAt(engine, 2, floats(mesh.custom))
        indexBuffer = IndexBuffer.Builder()
            .indexCount(mesh.indices.size)
            .bufferType(IndexBuffer.Builder.IndexType.USHORT)
            .build(engine)
        val ib = ByteBuffer.allocateDirect(mesh.indices.size * 2).order(ByteOrder.nativeOrder())
        ib.asShortBuffer().put(mesh.indices)
        indexBuffer.setBuffer(engine, ib)

        instance.setParameter("time", 0f)
        instance.setParameter("intensity", 0f)
        instance.setParameter("kind", 0f)
        instance.setParameter("density", 1f)
        instance.setParameter("rainSize", PrecipLook.RAIN_SIZE[0], PrecipLook.RAIN_SIZE[1])
        instance.setParameter("snowSize", PrecipLook.SNOW_SIZE[0], PrecipLook.SNOW_SIZE[1])
        PrecipLook.DISTANCE_FADE.let { instance.setParameter("distanceFade", it[0], it[1], it[2], it[3]) }
        instance.setParameter("rainColor", 0.5f, 0.5f, 0.5f)
        instance.setParameter("snowColor", 0.9f, 0.9f, 0.9f)

        RenderableManager.Builder(1)
            // The fall and the billboards stay within the unit cube plus a margin for the quads.
            .boundingBox(Box(0f, 0f, 0f, 1.2f, 1.2f, 1.2f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vertexBuffer, indexBuffer, 0, mesh.indices.size)
            .material(0, instance)
            .castShadows(false)
            .receiveShadows(false)
            .culling(true)
            .build(engine, entity)
        engine.transformManager.create(entity)
    }

    /** World transform of the volume (column-major 4×4), from FX_PRECIP_VOLUME or the block's box. */
    fun setVolume(matrix: FloatArray) {
        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(entity), matrix)
        hasVolume = true
    }

    fun show(scene: Scene, on: Boolean) {
        val want = on && hasVolume
        if (want == inScene) return
        if (want) scene.addEntity(entity) else scene.remove(entity)
        inScene = want
    }

    fun setColors(rain: FloatArray, snow: FloatArray) {
        instance.setParameter("rainColor", rain[0], rain[1], rain[2])
        instance.setParameter("snowColor", snow[0], snow[1], snow[2])
    }

    fun update(time: Float, intensity: Float, kind: Precip) {
        instance.setParameter("time", time)
        instance.setParameter("intensity", intensity)
        instance.setParameter("kind", if (kind == Precip.SNOW) 1f else 0f)
    }

    fun destroy(scene: Scene) {
        show(scene, false)
        engine.destroyEntity(entity)
        engine.destroyMaterialInstance(instance)
        engine.destroyVertexBuffer(vertexBuffer)
        engine.destroyIndexBuffer(indexBuffer)
        EntityManager.get().destroy(entity)
    }

    private fun floats(a: FloatArray): ByteBuffer {
        val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder())
        b.asFloatBuffer().put(a)
        return b
    }
}

/**
 * The snow layers SNOW_ROOF_* (LIGHT) and SNOW_GROUND_* (HEAVY). In static frames whole nodes go
 * in or out of the Scene at once (as in M4). While animated a layer settles in patches over 3 s
 * and melts the same way: the snow material's `coverage` goes 0 → 1 (see `snow.mat`). Each layer
 * gets its own instance of that material, so roofs and ground move independently. Without the
 * material (a .filamat that failed to load) layers simply appear and disappear.
 *
 * Why not "grow by height" as the spec first suggested (OPEN_QUESTIONS, M5): snow meshes are
 * grouped per area with their pivot at the lowest roof, so scaling lifts the caps of tall houses
 * through the buildings; and a 0.15 m cap at a tiny scale z-fights with the roof — it flickers.
 */
class SnowLayers(private val engine: Engine, private val scene: Scene) {

    private inner class Layer {
        var entities = IntArray(0)
        val instances = ArrayList<MaterialInstance>()
        val ramp = Ramp(0f)
        var inScene = false
        var appliedCoverage = -1f

        fun set(e: IntArray, material: Material?, asset: FilamentAsset?, table: GlbMaterialTable?) {
            entities = e
            ramp.target = 0f
            ramp.snap()
            inScene = false
            appliedCoverage = -1f
            if (material != null && asset != null && table != null) install(material, asset, table)
        }

        /** One instance of the snow material per original material of this layer. */
        private fun install(material: Material, asset: FilamentAsset, table: GlbMaterialTable) {
            val rm = engine.renderableManager
            val byOriginal = HashMap<Long, MaterialInstance>()
            for (entity in entities) {
                val ri = rm.getInstance(entity)
                if (ri == 0) continue
                val node = asset.getName(entity)
                val names = table.nodeMaterials[node].orEmpty()
                val colors = table.nodeVertexColors[node].orEmpty()
                for (p in 0 until rm.getPrimitiveCount(ri)) {
                    val info = names.getOrNull(p)?.let { table.materials[it] } ?: continue
                    val hasColor = colors.getOrElse(p) { false }
                    val original = rm.getMaterialInstanceAt(ri, p)
                    val key = original.nativeObject * 2 + if (hasColor) 1 else 0
                    val mi = byOriginal.getOrPut(key) {
                        material.createInstance().also { mi ->
                            val c = info.baseColor
                            mi.setParameter("baseColorFactor", c[0], c[1], c[2], c.getOrElse(3) { 1f })
                            mi.setParameter("roughnessFactor", info.roughness)
                            mi.setParameter("metallicFactor", info.metallic)
                            mi.setParameter("vertexColor", if (hasColor) 1f else 0f)
                            mi.setParameter("coverage", 1f)
                            instances += mi
                        }
                    }
                    rm.setMaterialInstanceAt(ri, p, mi)
                }
            }
        }

        fun apply() {
            val c = ramp.eased
            if (c > 0f && !inScene) {
                scene.addEntities(entities)
                inScene = true
            } else if (c == 0f && inScene) {
                scene.removeEntities(entities)
                inScene = false
            }
            if (c == appliedCoverage || c == 0f) return
            for (mi in instances) mi.setParameter("coverage", c)
            appliedCoverage = c
        }

        fun destroyInstances() {
            instances.forEach(engine::destroyMaterialInstance)
            instances.clear()
        }
    }

    private val roof = Layer()
    private val ground = Layer()
    private var level = SnowLevel.NONE

    val shown: SnowLevel get() = level

    /** Snow material instances made for the current asset (diagnostics: they must not pile up). */
    val instanceCount: Int get() = roof.instances.size + ground.instances.size

    /** New asset: its layers, with the snow material put in place when there is one. */
    fun set(
        roofEntities: IntArray,
        groundEntities: IntArray,
        material: Material? = null,
        asset: FilamentAsset? = null,
        table: GlbMaterialTable? = null,
    ) {
        roof.set(roofEntities, material, asset, table)
        ground.set(groundEntities, material, asset, table)
        level = SnowLevel.NONE
    }

    /** After the asset that used them is destroyed. */
    fun clear() {
        roof.destroyInstances()
        ground.destroyInstances()
        set(IntArray(0), IntArray(0))
    }

    fun setTarget(level: SnowLevel) {
        this.level = level
        roof.ramp.target = if (level != SnowLevel.NONE) 1f else 0f
        ground.ramp.target = if (level == SnowLevel.HEAVY) 1f else 0f
    }

    /** Animated: settle or melt a little. Returns true while anything is still moving. */
    fun step(dtMs: Long): Boolean {
        val a = roof.ramp.step(dtMs)
        val b = ground.ramp.step(dtMs)
        if (a) roof.apply()
        if (b) ground.apply()
        return a || b
    }

    /** Static frame: layers jump to their final state. */
    fun snap() {
        roof.ramp.snap()
        ground.ramp.snap()
        roof.apply()
        ground.apply()
    }
}
