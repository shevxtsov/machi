package app.machi.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.machi.render.SceneAssets
import app.machi.render.SceneRenderer

/**
 * One Android Auto session. Owns the renderer for the car surface: it lives as long as the
 * session, survives surface re-creation, and is paused while the app is not visible (ON_STOP).
 */
class MachiSession : Session() {

    private var renderer: SceneRenderer? = null
    private var surfaceHost: CarSurfaceHost? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                renderer?.resume()
            }

            override fun onStop(owner: LifecycleOwner) {
                renderer?.pause()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                surfaceHost?.unregister()
                surfaceHost = null
                renderer?.destroy()
                renderer = null
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val sceneRenderer = SceneRenderer(carContext).also {
            it.setDarkMode(carContext.isDarkMode)
            it.loadScene(SceneAssets.TEST_CUBE)
        }
        renderer = sceneRenderer
        surfaceHost = CarSurfaceHost(carContext, sceneRenderer).also { it.register() }
        return MainScreen(carContext, SceneAssets.PLACEHOLDER_TITLE)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        renderer?.setDarkMode(carContext.isDarkMode)
    }
}
