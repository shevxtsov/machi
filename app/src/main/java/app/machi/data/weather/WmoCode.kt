package app.machi.data.weather

/** Scene-facing weather categories (see the "WMO → state" table in the spec). */
enum class WeatherCategory { CLEAR, PARTLY_CLOUDY, OVERCAST, FOG, DRIZZLE, RAIN, SNOW, STORM, UNKNOWN }

/**
 * @param text short condition for the weather card
 * @param icing freezing drizzle/rain: wet look plus a light frost tint on roads
 */
data class WmoInfo(val text: String, val category: WeatherCategory, val icing: Boolean = false)

/** WMO weather interpretation codes as returned by Open-Meteo in `weather_code`. */
object WmoCode {
    fun describe(code: Int): WmoInfo = when (code) {
        0 -> WmoInfo("ясно", WeatherCategory.CLEAR)
        1 -> WmoInfo("малооблачно", WeatherCategory.PARTLY_CLOUDY)
        2 -> WmoInfo("переменная облачность", WeatherCategory.PARTLY_CLOUDY)
        3 -> WmoInfo("пасмурно", WeatherCategory.OVERCAST)
        45, 48 -> WmoInfo("туман", WeatherCategory.FOG)
        51, 53, 55 -> WmoInfo("морось", WeatherCategory.DRIZZLE)
        56, 57 -> WmoInfo("ледяная морось", WeatherCategory.DRIZZLE, icing = true)
        61, 63, 65 -> WmoInfo("дождь", WeatherCategory.RAIN)
        66, 67 -> WmoInfo("ледяной дождь", WeatherCategory.RAIN, icing = true)
        71, 73, 75, 77 -> WmoInfo("снег", WeatherCategory.SNOW)
        80, 81, 82 -> WmoInfo("ливень", WeatherCategory.RAIN)
        85, 86 -> WmoInfo("снегопад", WeatherCategory.SNOW)
        95, 96, 99 -> WmoInfo("гроза", WeatherCategory.STORM)
        else -> WmoInfo("код $code", WeatherCategory.UNKNOWN)
    }
}
