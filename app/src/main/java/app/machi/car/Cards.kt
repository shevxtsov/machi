package app.machi.car

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.machi.R

/** Cards on the main Android Auto screen. Order here is the order on screen. */
enum class CardId(@StringRes val titleRes: Int, @DrawableRes val iconRes: Int) {
    SPEED(R.string.card_speed, R.drawable.ic_card_speed),
    FUEL(R.string.card_fuel, R.drawable.ic_card_fuel),
    RANGE(R.string.card_range, R.drawable.ic_card_range),
    ODOMETER(R.string.card_odometer, R.drawable.ic_card_odometer),
    WEATHER(R.string.card_weather, R.drawable.ic_card_weather),
}

/**
 * One card. [title] never changes during a session (GridTemplate refresh rule);
 * everything that changes goes into [text].
 */
data class Card(
    val id: CardId,
    val title: String,
    val text: String,
    /** Highlights the icon in red (e.g. low fuel). */
    val alert: Boolean = false,
)
