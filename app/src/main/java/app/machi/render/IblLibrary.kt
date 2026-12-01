package app.machi.render

import android.util.Log
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.utils.KTX1Loader
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Image-based lighting sets (day_clear, day_overcast, night) made by cmgen 1.81.0 from CC0
 * HDRIs. Used for lighting only: the background is a flat colour from the preset.
 *
 * Bytes are read on Dispatchers.IO by the caller; [create] runs on the main thread, once per
 * city load, so switching presets never allocates.
 */
class IblLibrary(private val engine: Engine) {
    private val bundles = HashMap<String, KTX1Loader.IndirectLightBundle>()

    val names: Set<String> get() = bundles.keys

    fun create(sets: Map<String, ByteArray>) {
        for ((name, bytes) in sets) {
            if (name in bundles) continue
            try {
                val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
                buffer.put(bytes).flip()
                bundles[name] = KTX1Loader.createIndirectLight(engine, buffer, KTX1Loader.Options())
            } catch (e: Exception) {
                Log.e(TAG, "Cannot create IBL '$name'", e)
            }
        }
    }

    operator fun get(name: String): IndirectLight? = bundles[name]?.indirectLight

    /**
     * Destroys the sets not in [keep] (a new city that does not use them). The caller makes sure
     * none of them is the Scene's IndirectLight at that moment.
     */
    fun retain(keep: Set<String>) {
        val drop = bundles.keys - keep
        for (name in drop) bundles.remove(name)?.let(::destroy)
        if (drop.isNotEmpty()) Log.i(TAG, "IBL sets destroyed: $drop")
    }

    fun destroy() {
        bundles.values.forEach(::destroy)
        bundles.clear()
    }

    private fun destroy(b: KTX1Loader.IndirectLightBundle) {
        b.indirectLight?.let(engine::destroyIndirectLight)
        b.cubemap?.let(engine::destroyTexture)
    }

    private companion object {
        const val TAG = "IblLibrary"
    }
}
