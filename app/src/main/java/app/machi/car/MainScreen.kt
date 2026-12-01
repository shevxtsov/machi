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
 *
 * The panel title is the scene name of the chosen city ([sceneTitle]). A new city (M6) is the same
 * screen with the same template type, the same cards and card titles; only the panel title changes,
 * through the same throttled invalidate(). Chosen in Android Auto, the city changes while the
 * settings screen is on top, so the new title is just there when the user goes back (a back
 * operation: the host allows a changed template then); chosen on the phone while this screen is
 * shown, the title changes in place — see OPEN_QUESTIONS (M6) on how the host may count that.
 */
class MainScreen(
    carContext: CarContext,
    private val sceneTitle: StateFlow<String>,
    private val carData: CarDataSource,
    private val weather: StateFlow<WeatherState?>,
    private val onRefreshWeather: () -> Unit,
    private val settingsScreen: () -> Screen,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : Screen(carContext) {

    /** What the panel shows: its title, and the cards once the set is fixed (null = loading). */
    data class Panel(val title: String, val cards: List<Card>?)

    private val cardsBuilder = CardsTemplateBuilder(carContext)
    private val refresher = ScreenRefresher<Panel>(this).also { it.seed(Panel(sceneTitle.value, null)) }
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
    val shownCards: List<Card>? get() = refresher.shown?.cards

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
        combine(carData.snapshot, weather, minutes, sceneTitle) { s, _, _, _ -> s }.collect { s ->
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
        val cards = cardSet?.let { ids ->
            CardSetPolicy.texts(ids, titles::getValue, carData.snapshot.value, weather.value, wallClock())
        }
        refresher.submit(Panel(sceneTitle.value, cards))
    }

    override fun onGetTemplate(): Template {
        // The title is always the current city's: coming back from the settings after a city
        // change, the very first template already has it (the throttled refresh then repeats it).
        val title = sceneTitle.value
        val cards = refresher.shown?.cards
        val grid = if (cards == null) {
            cardsBuilder.loading(title)
        } else {
            cardsBuilder.build(title, cards) { id -> if (id == CardId.WEATHER) onRefreshWeather() }
        }
        return MapWithContentTemplate.Builder()
            .setContentTemplate(grid)
            .setActionStrip(ActionStrip.Builder().addAction(settingsAction).build())
            .build()
    }
}
