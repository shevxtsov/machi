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
import app.machi.settings.Settings
import app.machi.settings.SettingsRepository
import app.machi.settings.WeatherSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Settings in Android Auto: city (only Osaka in v1), live mode toggle, weather source, diagnostics. */
class SettingsScreen(
    carContext: CarContext,
    private val settings: SettingsRepository,
    private val cityName: String,
    private val diagnosticsScreen: () -> Screen,
) : Screen(carContext) {

    private val refresher = ScreenRefresher<Settings>(this)
    private var job: Job? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                job = lifecycleScope.launch { settings.settings.collect { refresher.submit(it) } }
            }

            override fun onStop(owner: LifecycleOwner) {
                job?.cancel()
                refresher.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val s = refresher.shown ?: settings.settings.value
        val weatherText = carContext.getString(
            if (s.weatherSource == WeatherSource.HERE) R.string.settings_weather_here else R.string.settings_weather_city,
        )
        val list = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.settings_city))
                    .addText(cityName)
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
