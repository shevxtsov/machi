package app.machi.car

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.machi.R
import app.machi.data.car.CarSnapshot
import app.machi.data.weather.WeatherState
import kotlin.math.max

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

/** Which cards a session shows. Decided once, then fixed until the session ends. */
object CardSetPolicy {
    /** How long to wait for the first statuses before fixing the card set. */
    const val SETTLE_MS = 3_000L

    /**
     * UNIMPLEMENTED (or no permission) → the card is gone for the session;
     * UNAVAILABLE or nothing yet → the card stays and shows «—».
     * Weather is always there and survives a tight host limit.
     */
    fun cards(s: CarSnapshot, limit: Int): List<CardId> {
        val car = buildList {
            if (!(s.rawSpeedMps.isAbsent && s.displaySpeedMps.isAbsent)) add(CardId.SPEED)
            if (!s.fuelPercent.isAbsent) add(CardId.FUEL)
            if (!s.rangeRemainingMeters.isAbsent) add(CardId.RANGE)
            if (!s.odometerMeters.isAbsent) add(CardId.ODOMETER)
        }
        return car.take(max(0, limit - 1)) + CardId.WEATHER
    }

    fun texts(
        ids: List<CardId>,
        titleOf: (CardId) -> String,
        s: CarSnapshot,
        weather: WeatherState?,
        nowEpochMs: Long,
    ): List<Card> = ids.map { id ->
        when (id) {
            CardId.SPEED -> Card(id, titleOf(id), CardFormatter.speed(s))
            CardId.FUEL -> Card(id, titleOf(id), CardFormatter.fuel(s), alert = s.energyIsLow.valid == true)
            CardId.RANGE -> Card(id, titleOf(id), CardFormatter.range(s))
            CardId.ODOMETER -> Card(id, titleOf(id), CardFormatter.odometer(s))
            CardId.WEATHER -> Card(id, titleOf(id), CardFormatter.weather(weather, nowEpochMs))
        }
    }
}

/**
 * invalidate() at most once a second and only when a shown line changed.
 * Pure state machine: the screen asks [submit] how long to wait, then calls [flush].
 */
class RefreshThrottle<T>(private val minIntervalMs: Long = 1_000L) {
    var shown: T? = null
        private set
    private var pending: T? = null
    private var hasPending = false
    private var lastFlushAtMs: Long? = null

    /** The content the screen starts with: no refresh is owed for it, and the next change is not delayed. */
    fun seed(content: T) {
        if (shown == null) shown = content
    }

    /** Returns how many ms to wait before [flush], or null when nothing needs refreshing. */
    fun submit(content: T, nowMs: Long): Long? {
        if (content == shown) {
            pending = null
            hasPending = false
            return null
        }
        pending = content
        hasPending = true
        val last = lastFlushAtMs ?: return 0
        return (last + minIntervalMs - nowMs).coerceAtLeast(0)
    }

    /** Commits the pending content. Returns true when the screen must call invalidate(). */
    fun flush(nowMs: Long): Boolean {
        if (!hasPending) return false
        val p = pending
        hasPending = false
        pending = null
        if (p == shown) return false
        shown = p
        lastFlushAtMs = nowMs
        return true
    }
}
