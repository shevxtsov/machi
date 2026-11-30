package app.machi.car

import android.graphics.Rect
import android.util.Log
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import app.machi.render.PixelRect
import app.machi.render.SceneRenderer

/** Connects the surface Android Auto gives us to the SceneRenderer. Callbacks come on the main thread. */
class CarSurfaceHost(
    private val carContext: CarContext,
    private val renderer: SceneRenderer,
) : SurfaceCallback {

    fun register() {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
    }

    fun unregister() {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface
        Log.i(TAG, "Surface available: ${surfaceContainer.width}x${surfaceContainer.height} dpi=${surfaceContainer.dpi}")
        if (surface == null) return
        renderer.attach(surface)
        renderer.resize(surfaceContainer.width, surfaceContainer.height)
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        Log.i(TAG, "Visible area: $visibleArea")
        renderer.setVisibleArea(visibleArea.toPixelRect())
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        Log.i(TAG, "Stable area: $stableArea")
        renderer.setStableArea(stableArea.toPixelRect())
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        Log.i(TAG, "Surface destroyed")
        renderer.detach()
    }

    private fun Rect.toPixelRect() = PixelRect(left, top, right, bottom)

    private companion object {
        const val TAG = "CarSurfaceHost"
    }
}
