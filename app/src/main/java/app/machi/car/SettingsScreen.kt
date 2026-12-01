package app.machi.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.machi.R
import app.machi.city.City
import app.machi.settings.Settings
import app.machi.settings.SettingsRepository
import app.machi.settings.WeatherSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Settings in Android Auto: city (opens [CityScreen]), live mode toggle, weather source,
 * diagnostics. Four fixed rows; a change refreshes the same template (values are in the row text).
 */
class SettingsScreen(
    carContext: CarContext,
    private val settings: SettingsRepository,
    private val city: StateFlow<City>,
    private val cityScreen: () -> Screen,
    private val diagnosticsScreen: () -> Screen,
) : Screen(carContext) {

    private data class Shown(val settings: Settings, val cityName: String)

    private val refresher = ScreenRefresher<Shown>(this)
    private var job: Job? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                job = lifecycleScope.launch {
                    combine(settings.settings, city) { s, c -> Shown(s, c.name) }.collect { refresher.submit(it) }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                job?.cancel()
                refresher.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val shown = refresher.shown ?: Shown(settings.settings.value, city.value.name)
        val s = shown.settings
        val weatherText = carContext.getString(
            if (s.weatherSource == WeatherSource.HERE) R.string.settings_weather_here else R.string.settings_weather_city,
        )
        val list = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.settings_city))
                    .addText(shown.cityName)
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(cityScreen()) }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.settings_animate))
                    .setToggle(
                        Toggle.Builder { checked -> settings.setAnimateWhenParked(checked) }
                            .setChecked(s.animateWhenParked)
                            .build(),
                    )
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.settings_weather))
                    .addText(weatherText)
                    .setOnClickListener {
                        settings.setWeatherSource(
                            if (s.weatherSource == WeatherSource.HERE) WeatherSource.SCENE_CITY else WeatherSource.HERE,
                        )
                    }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.settings_diagnostics))
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(diagnosticsScreen()) }
                    .build(),
            )
            .build()
        return ListTemplate.Builder()
            .setHeader(
                Header.Builder()
                    .setTitle(carContext.getString(R.string.action_settings))
                    .setStartHeaderAction(Action.BACK)
                    .build(),
            )
            .setSingleList(list)
            .build()
    }
}
