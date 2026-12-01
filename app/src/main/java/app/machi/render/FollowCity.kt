package app.machi.render

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * What [followCity] drives: [SceneRenderer] with [City] and [SceneFrame]. Generic so the order of
 * calls is unit-tested with plain values.
 */
interface CityScene<C, F> {
    fun loadCity(city: C)
    fun setFrame(frame: F)
    fun setCameraOverride(setup: CameraSetup?)
}

/**
 * Keeps the scene on the chosen city (M6): the Android Auto session and the phone preview both
 * run this while their scene is visible.
 *
 * Everything for one city happens in one coroutine and in this order: [CityScene.loadCity],
 * then the city's debug camera and its frames. A new city cancels (and waits for) the previous
 * city's collection before its own starts, so no frame or camera pose computed for the old city
 * can reach the new one. Collecting the same city again (screen shown again) loads nothing.
 */
suspend fun <C, F> CityScene<C, F>.followCity(
    city: Flow<C>,
    frames: (C) -> Flow<F>,
    cameraOverride: (C) -> Flow<CameraSetup?>,
    onFrame: (C, F) -> Unit = { _, _ -> },
) {
    city.collectLatest { c ->
        loadCity(c)
        coroutineScope {
            launch { cameraOverride(c).collect(::setCameraOverride) }
            frames(c).collect { frame ->
                setFrame(frame)
                onFrame(c, frame)
            }
        }
    }
}
