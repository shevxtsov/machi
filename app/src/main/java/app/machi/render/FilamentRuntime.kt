package app.machi.render

import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.utils.Utils

/** Loads Filament's native libraries once per process. */
object FilamentRuntime {
    @Volatile
    private var initialized = false

    fun init() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            Gltfio.init() // filament-jni + gltfio-jni
            Utils.init() // filament-utils-jni (KTX loader, IBL helpers)
            initialized = true
        }
    }
}
