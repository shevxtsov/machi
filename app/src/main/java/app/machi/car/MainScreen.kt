package app.machi.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.machi.R
import app.machi.data.car.CarDataSource
import app.machi.data.car.bindTo
import app.machi.data.weather.WeatherState
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * Main Android Auto screen: the 3D block fills the surface (SceneRenderer via SurfaceCallback),
 * the cards sit on top in a GridTemplate.
 *
 * Card rules: the set is fixed once per session (after the first statuses or 3 s, whichever
 * comes first); titles never change; invalidate() at most once a second and only when a shown
 * line changed.
 */
class MainScreen(
    carContext: CarContext,
    private val sceneTitle: String,
    private val carData: CarDataSource,
    private val weather: StateFlow<WeatherState?>,
    private val onRefreshWeather: () -> Unit,
    private val settingsScreen: () -> Screen,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : Screen(carContext) {

    private val cardsBuilder = CardsTemplateBuilder(carContext)
    private val refresher = ScreenRefresher<List<Card>>(this)
    private val titles = CardId.entries.associateWith { carContext.getString(it.titleRes) }
    private var cardSet: List<CardId>? = null
    private var collectJob: Job? = null

    private val settingsAction: Action by lazy {
        Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_settings)).build())
            .setOnClickListener { screenManager.push(settingsScreen()) }
            .build()
    }

    init {
        carData.bindTo(lifecycle) // CarInfo listeners: subscribe on ON_START, unsubscribe on ON_STOP
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                collectJob = lifecycleScope.launch { collectCards() }
            }

            override fun onStop(owner: LifecycleOwner) {
                collectJob?.cancel()
                refresher.cancel()
            }
        })
    }

    /** Cards actually shown (null while the set is not fixed yet). Exposed for tests. */
    val shownCards: List<Card>? get() = refresher.shown

    private suspend fun collectCards() = coroutineScope {
        if (cardSet == null) {
            launch {
                delay(CardSetPolicy.SETTLE_MS)
                settle()
            }
        }
        // A slow tick keeps the weather age («2 ч назад») current.
        val minutes = flow {
            while (true) {
                emit(Unit)
                delay(60_000L)
            }
        }
        combine(carData.snapshot, weather, minutes) { s, w, _ -> s to w }.collect { (s, w) ->
            if (cardSet == null && s.allGroupsReported) settle()
            publish()
        }
    }

    private fun settle() {
        if (cardSet != null) return
        cardSet = CardSetPolicy.cards(carData.snapshot.value, cardsBuilder.gridLimit)
        publish()
    }

    private fun publish() {
        val ids = cardSet ?: return
        refresher.submit(
            CardSetPolicy.texts(ids, titles::getValue, carData.snapshot.value, weather.value, wallClock()),
        )
    }

    override fun onGetTemplate(): Template {
        val cards = refresher.shown
        val grid = if (cards == null) {
            cardsBuilder.loading(sceneTitle)
        } else {
            cardsBuilder.build(sceneTitle, cards) { id -> if (id == CardId.WEATHER) onRefreshWeather() }
        }
        return MapWithContentTemplate.Builder()
            .setContentTemplate(grid)
            .setActionStrip(ActionStrip.Builder().addAction(settingsAction).build())
            .build()
    }
}
