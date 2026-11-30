package app.machi.car

import androidx.car.app.hardware.common.CarUnit
import app.machi.data.car.CarSnapshot
import app.machi.data.weather.WeatherState
import app.machi.data.weather.WmoCode
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Card texts. Pure functions: everything they need comes in as arguments. */
object CardFormatter {
    const val NO_VALUE = "—"
    private const val NBSP = ' '
    private const val MINUS = '−'
    private const val KM_PER_MILE = 1.609344

    /** Display speed if the car sends it, else raw; whole numbers; unit from the car, else km/h. */
    fun speed(s: CarSnapshot): String {
        val mps = s.displaySpeedMps.valid ?: s.rawSpeedMps.valid ?: return NO_VALUE
        return when (s.speedDisplayUnit.valid) {
            CarUnit.MILES_PER_HOUR -> "${(mps * 3.6 / KM_PER_MILE).roundToInt()}${NBSP}миль/ч"
            CarUnit.METERS_PER_SEC -> "${mps.roundToInt()}${NBSP}м/с"
            else -> "${(mps * 3.6).roundToInt()}${NBSP}км/ч"
        }
    }

    fun fuel(s: CarSnapshot): String {
        val p = s.fuelPercent.valid ?: return NO_VALUE
        return "${p.roundToInt().coerceIn(0, 100)}$NBSP%"
    }

    /** Range rounded to 5 km (or 5 miles when the car shows miles). */
    fun range(s: CarSnapshot): String {
        val m = s.rangeRemainingMeters.valid ?: return NO_VALUE
        val miles = s.energyDistanceUnit.valid == CarUnit.MILE
        val v = if (miles) m / 1000.0 / KM_PER_MILE else m / 1000.0
        val rounded = ((v / 5.0).roundToLong() * 5).coerceAtLeast(0)
        return "${groupThousands(rounded)}$NBSP${if (miles) "миль" else "км"}"
    }

    /** Odometer in whole kilometres (or miles), digits grouped: «23 517 км». */
    fun odometer(s: CarSnapshot): String {
        val m = s.odometerMeters.valid ?: return NO_VALUE
        val miles = s.mileageDistanceUnit.valid == CarUnit.MILE
        val v = floor(if (miles) m / 1000.0 / KM_PER_MILE else m / 1000.0).toLong()
        return "${groupThousands(v)}$NBSP${if (miles) "миль" else "км"}"
    }

    /** «−7° · снег»; data older than an hour → «−7° · 2 ч назад». */
    fun weather(w: WeatherState?, nowEpochMs: Long): String {
        if (w == null) return NO_VALUE
        val temp = temperature(w.tempC)
        return if (w.isStale(nowEpochMs)) "$temp · ${age(w.ageMs(nowEpochMs))} назад"
        else "$temp · ${WmoCode.describe(w.wmo).text}"
    }

    fun temperature(celsius: Double): String {
        val t = celsius.roundToInt()
        return if (t < 0) "$MINUS${-t}°" else "$t°"
    }

    fun age(ms: Long): String {
        val minutes = ms / 60_000
        val hours = minutes / 60
        return when {
            hours >= 24 -> "${hours / 24}${NBSP}д"
            hours >= 1 -> "$hours${NBSP}ч"
            else -> "$minutes${NBSP}мин"
        }
    }

    fun groupThousands(n: Long): String {
        val digits = n.toString()
        if (digits.length <= 4) return digits // «4096», as Russian typography prefers
        return digits.reversed().chunked(3).joinToString(NBSP.toString()).reversed()
    }
}
