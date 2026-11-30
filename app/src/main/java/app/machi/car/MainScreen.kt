package app.machi.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.core.graphics.drawable.IconCompat
import app.machi.R

/**
 * Main Android Auto screen: the 3D block fills the surface (drawn by SceneRenderer via the
 * SurfaceCallback), and the cards sit on top in a GridTemplate.
 *
 * M1: cards are placeholders; live values arrive in M2.
 */
class MainScreen(
    carContext: CarContext,
    private val sceneTitle: String,
) : Screen(carContext) {

    private val cardsBuilder = CardsTemplateBuilder(carContext)

    /** Fixed for the whole session: the set and order of cards never changes after start. */
    private val cards: List<Card> = CardId.entries.map { id ->
        Card(id, carContext.getString(id.titleRes), carContext.getString(R.string.card_no_value))
    }

    private val settingsAction: Action by lazy {
        Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_settings)).build())
            .setOnClickListener { screenManager.push(SettingsScreen(carContext)) }
            .build()
    }

    override fun onGetTemplate(): Template {
        val grid = cardsBuilder.build(sceneTitle, cards) { /* weather refresh arrives in M2 */ }
        return MapWithContentTemplate.Builder()
            .setContentTemplate(grid)
            .setActionStrip(ActionStrip.Builder().addAction(settingsAction).build())
            .build()
    }
}
