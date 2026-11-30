package app.machi.render

import app.machi.data.weather.Coordinates

/**
 * Temporary scene references for M1–M2. From M3 the scene file, title and coordinates come
 * from assets/cities/<id>/city.json via CityRegistry, and this object goes away.
 */
object SceneAssets {
    const val TEST_CUBE = "debug/test_cube.glb"
    const val PLACEHOLDER_TITLE = "Осака · Синсэкай"
    const val CITY_NAME = "Осака"
    val CITY_COORDINATES = Coordinates(34.652, 135.506)
}
