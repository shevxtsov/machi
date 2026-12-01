package app.machi.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.machi.R
import app.machi.city.City
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * City choice in Android Auto (settings → city): one radio row per city found by CityRegistry —
 * the list is whatever folders are in assets/cities, the code knows no city. Picking one stores it
 * (the DataStore shared with the phone) and goes back to the settings; the scene and the card panel
 * title follow by themselves, nothing restarts. Depth: main → settings → city, three templates.
 */
class CityScreen(
    carContext: CarContext,
    private val cities: List<City>,
    private val city: StateFlow<City>,
    private val onPick: (String) -> Unit,
) : Screen(carContext) {

    private val refresher = ScreenRefresher<String>(this)
    private var job: Job? = null

    /** Rows the host accepts in a list; more cities than that are cut (logged once). */
    private val shownCities: List<City> by lazy {
        val limit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(DEFAULT_LIST_LIMIT)
        if (cities.size > limit) android.util.Log.w(TAG, "${cities.size} cities, the host shows $limit")
        cities.take(limit)
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                job = lifecycleScope.launch { city.collect { refresher.submit(it.id) } }
            }

            override fun onStop(owner: LifecycleOwner) {
                job?.cancel()
                refresher.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val selectedId = refresher.shown ?: city.value.id
        val list = ItemList.Builder()
        for (c in shownCities) {
            list.addItem(Row.Builder().setTitle(c.name).addText(c.sceneTitle).build())
        }
        if (shownCities.isNotEmpty()) {
            list.setSelectedIndex(shownCities.indexOfFirst { it.id == selectedId }.coerceAtLeast(0))
            list.setOnSelectedListener { index ->
                shownCities.getOrNull(index)?.let { picked ->
                    if (picked.id != selectedId) onPick(picked.id)
                    screenManager.pop()
                }
            }
        }
        return ListTemplate.Builder()
            .setHeader(
                Header.Builder()
                    .setTitle(carContext.getString(R.string.settings_city))
                    .setStartHeaderAction(Action.BACK)
                    .build(),
            )
            .setSingleList(list.build())
            .build()
    }

    private companion object {
        const val TAG = "CityScreen"

        /** Conservative fallback when the host does not report constraints (tests, old hosts). */
        const val DEFAULT_LIST_LIMIT = 6
    }
}
