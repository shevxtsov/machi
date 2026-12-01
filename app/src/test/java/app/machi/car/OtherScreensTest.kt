package app.machi.car

import android.os.Looper
import androidx.car.app.OnDoneCallback
import androidx.car.app.Screen
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.machi.data.car.CarDataSource
import app.machi.data.car.CarSnapshot
import app.machi.data.car.MotionState
import app.machi.data.weather.WeatherState
import app.machi.data.weather.WeatherStatus
import app.machi.city.AssetSource
import app.machi.city.CityRegistry
import app.machi.settings.SettingsRepository
import app.machi.settings.WeatherSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class OtherScreensTest {

    @get:Rule val tmp = TemporaryFolder()

    private val carContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After fun tearDown() = scope.cancel()

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private val car = object : CarDataSource {
        override val snapshot = MutableStateFlow(CarSnapshot())
        override val motion = MutableStateFlow(MotionState.UNKNOWN)
        override fun acquire() = Unit
        override fun release() = Unit
    }

    @Test fun diagnosticsHasFixedRows() {
        val screen = DiagnosticsScreen(
            carContext, car, MutableStateFlow<WeatherState?>(null), MutableStateFlow(WeatherStatus()),
            carApiLevel = { 7 }, thermalStatus = { "NONE" },
        )
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        idle(1_100)
        val list = screen.onGetTemplate() as ListTemplate
        val rows = list.singleList!!.items.map { it as Row }
        assertEquals(
            listOf("Скорость", "Топливо и запас хода", "Пробег", "Машина", "Состояние", "Погода"),
            rows.map { it.title.toString() },
        )
        assertTrue(rows[0].texts[0].toString().startsWith("raw: PENDING"))
        assertEquals("Car API 7", rows[3].texts[1].toString())
    }

    @Test fun settingsTogglesWeatherSource() {
        val settings = SettingsRepository(
            PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("s.preferences_pb").also { it.delete() } },
            scope,
        )
        val screen = SettingsScreen(carContext, settings, MutableStateFlow(osaka), { error("not used") }) { error("not used") }
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        idle(100)
        val rows = (screen.onGetTemplate() as ListTemplate).singleList!!.items.map { it as Row }
        assertEquals(listOf("Город", "Анимация на стоянке", "Погода", "Диагностика"), rows.map { it.title.toString() })
        assertEquals("Осака", rows[0].texts[0].toString())
        assertEquals("здесь", rows[2].texts[0].toString())

        rows[2].onClickDelegate!!.sendClick(object : OnDoneCallback {})
        repeat(20) { idle(50) }
        assertEquals(WeatherSource.SCENE_CITY, settings.settings.value.weatherSource)
    }

    // ---- M6: city choice ------------------------------------------------------------------

    private val registry = CityRegistry(
        object : AssetSource {
            private val root = File("src/main/assets")
            private val osakaJson = File(root, "cities/osaka/city.json").readText()
            private val files = mapOf(
                "cities/osaka/city.json" to osakaJson,
                "cities/sapporo/city.json" to File("src/debug/assets/cities/sapporo/city.json").readText(),
                "cities/kyoto/city.json" to osakaJson.replace("\"osaka\"", "\"kyoto\"").replace("Осака", "Киото"),
            )
            override fun list(dir: String) = files.keys.filter { it.startsWith("$dir/") }
                .map { it.removePrefix("$dir/").substringBefore('/') }.distinct()
            override fun readText(path: String) = files[path]
        },
        language = "ru",
    )
    private val osaka get() = registry.find("osaka")!!

    private fun settingsRepository() = SettingsRepository(
        PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("c.preferences_pb").also { it.delete() } },
        scope,
    )

    @Test fun settingsCityRowFollowsTheChosenCityAndOpensTheList() {
        val city = MutableStateFlow(osaka)
        var opened = 0
        val screen = SettingsScreen(carContext, settingsRepository(), city, { opened++; CityScreen(carContext, registry.cities, city) {} }) {
            error("not used")
        }
        val controller = ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        idle(1_100)
        fun cityRow() = (screen.onGetTemplate() as ListTemplate).singleList!!.items.first() as Row
        assertEquals("Осака", cityRow().texts[0].toString())
        assertTrue(cityRow().isBrowsable)

        // The city changes (on the phone, say): the same four rows, a new value, one refresh.
        controller.reset()
        city.value = registry.find("sapporo")!!
        idle(1_100)
        assertEquals(1, controller.templatesReturned.size)
        val rows = (controller.templatesReturned.single() as ListTemplate).singleList!!.items.map { (it as Row).title.toString() }
        assertEquals(listOf("Город", "Анимация на стоянке", "Погода", "Диагностика"), rows)
        assertEquals("Саппоро (тест)", cityRow().texts[0].toString())

        cityRow().onClickDelegate!!.sendClick(object : OnDoneCallback {})
        idle(10)
        assertEquals(1, opened)
    }

    private val screens get() = carContext.getCarService(TestScreenManager::class.java)

    /** Something under the city list, so that it can go back. */
    private fun pushRoot() = screens.push(
        object : Screen(carContext) {
            override fun onGetTemplate() = MessageTemplate.Builder("root").build()
        },
    )

    @Test fun cityListShowsEveryCityAndPickingOneStoresItAndGoesBack() {
        val city = MutableStateFlow(osaka)
        val picked = ArrayList<String>()
        val screen = CityScreen(carContext, registry.cities, city) { picked += it }
        pushRoot()
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        idle(10)
        val list = (screen.onGetTemplate() as ListTemplate)
        assertEquals("Город", list.header!!.title.toString())
        val items = list.singleList!!
        // Every folder of assets/cities, sorted by id; the code names none of them.
        assertEquals(listOf("Киото", "Осака", "Саппоро (тест)"), items.items.map { (it as Row).title.toString() })
        assertEquals("Саппоро · тестовый квартал", (items.items[2] as Row).texts[0].toString())
        assertEquals("the chosen city is selected", 1, items.selectedIndex)

        items.onSelectedDelegate!!.sendSelected(2, object : OnDoneCallback {})
        idle(10)
        assertEquals(listOf("sapporo"), picked)
        // Back to the settings after the pick (main → settings → city stays within the template limit).
        assertTrue(screen in screens.screensRemoved)

        // Picking the city already chosen stores nothing.
        val again = CityScreen(carContext, registry.cities, city) { picked += it }
        ScreenController(again).moveToState(Lifecycle.State.RESUMED)
        idle(10)
        (again.onGetTemplate() as ListTemplate).singleList!!.onSelectedDelegate!!.sendSelected(1, object : OnDoneCallback {})
        idle(10)
        assertEquals(listOf("sapporo"), picked)
    }

    @Test fun pickedCityReachesTheSharedSettings() {
        val settings = settingsRepository()
        val screen = CityScreen(carContext, registry.cities, MutableStateFlow(osaka), settings::setCity)
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        idle(10)
        (screen.onGetTemplate() as ListTemplate).singleList!!.onSelectedDelegate!!.sendSelected(0, object : OnDoneCallback {})
        repeat(20) { idle(50) }
        assertEquals("kyoto", settings.settings.value.cityId)
        assertEquals("kyoto", registry.resolve(settings.settings.value.cityId).id)
    }

    @Test fun permissionScreenAsksForAllMissingPermissions() {
        val screen = PermissionScreen(carContext, CarPermissions.REQUIRED) {}
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        val t = screen.onGetTemplate() as MessageTemplate
        assertEquals("Нужен доступ к данным машины и геолокации", t.message.toString())
        assertEquals(2, t.actions.size)
        assertEquals("Разрешить на телефоне", t.actions[0].title.toString())
    }
}
