package app.machi.car

import android.os.Looper
import androidx.car.app.OnDoneCallback
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestCarContext
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.machi.data.car.CarDataSource
import app.machi.data.car.CarSnapshot
import app.machi.data.car.MotionState
import app.machi.data.weather.WeatherState
import app.machi.data.weather.WeatherStatus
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
        val screen = SettingsScreen(carContext, settings, "Осака") { error("not used") }
        ScreenController(screen).moveToState(Lifecycle.State.RESUMED)
        idle(100)
        val rows = (screen.onGetTemplate() as ListTemplate).singleList!!.items.map { it as Row }
        assertEquals(listOf("Город", "Анимация на стоянке", "Погода", "Диагностика"), rows.map { it.title.toString() })
        assertEquals("здесь", rows[2].texts[0].toString())

        rows[2].onClickDelegate!!.sendClick(object : OnDoneCallback {})
        repeat(20) { idle(50) }
        assertEquals(WeatherSource.SCENE_CITY, settings.settings.value.weatherSource)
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
