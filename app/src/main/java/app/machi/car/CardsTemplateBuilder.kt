package app.machi.car

import androidx.car.app.CarContext
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.core.graphics.drawable.IconCompat

/**
 * Builds the GridTemplate shown inside MapWithContentTemplate.
 *
 * The host treats a new GridTemplate as a refresh (not a new step) only if the previous one
 * was loading, or the template title, the number of items and every item title stay the same.
 * So titles are fixed labels and the values go into the item text.
 */
class CardsTemplateBuilder(private val carContext: CarContext) {

    private val icons = HashMap<Pair<CardId, Boolean>, CarIcon>()

    /** Maximum number of grid items the host accepts. */
    val gridLimit: Int by lazy {
        runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        }.getOrDefault(DEFAULT_GRID_LIMIT)
    }

    /** Shown while the card set is being decided (first statuses, up to 3 s). */
    fun loading(title: String): GridTemplate = GridTemplate.Builder()
        .setHeader(Header.Builder().setTitle(title).build())
        .setLoading(true)
        .build()

    fun build(title: String, cards: List<Card>, onCardClick: (CardId) -> Unit): GridTemplate {
        val items = ItemList.Builder()
        cards.take(gridLimit).forEach { card ->
            val item = GridItem.Builder()
                .setTitle(card.title)
                .setText(card.text)
                .setImage(icon(card), GridItem.IMAGE_TYPE_ICON)
            if (card.id == CardId.WEATHER) item.setOnClickListener { onCardClick(card.id) }
            items.addItem(item.build())
        }
        return GridTemplate.Builder()
            .setHeader(Header.Builder().setTitle(title).build())
            .setSingleList(items.build())
            .build()
    }

    private fun icon(card: Card): CarIcon = icons.getOrPut(card.id to card.alert) {
        val builder = CarIcon.Builder(IconCompat.createWithResource(carContext, card.id.iconRes))
        if (card.alert) builder.setTint(CarColor.RED)
        builder.build()
    }

    companion object {
        /** Conservative fallback when the host does not report constraints (tests, old hosts). */
        const val DEFAULT_GRID_LIMIT = 6
    }
}
