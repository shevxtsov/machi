package app.machi.data.weather

import app.machi.data.weather.WeatherCategory.CLEAR
import app.machi.data.weather.WeatherCategory.DRIZZLE
import app.machi.data.weather.WeatherCategory.FOG
import app.machi.data.weather.WeatherCategory.OVERCAST
import app.machi.data.weather.WeatherCategory.PARTLY_CLOUDY
import app.machi.data.weather.WeatherCategory.RAIN
import app.machi.data.weather.WeatherCategory.SNOW
import app.machi.data.weather.WeatherCategory.STORM
import app.machi.data.weather.WeatherCategory.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Test

class WmoCodeTest {

    /** Every row of the "WMO codes → state" table in the spec. */
    private val table = listOf(
        listOf(0) to WmoInfo("ясно", CLEAR),
        listOf(1) to WmoInfo("малооблачно", PARTLY_CLOUDY),
        listOf(2) to WmoInfo("переменная облачность", PARTLY_CLOUDY),
        listOf(3) to WmoInfo("пасмурно", OVERCAST),
        listOf(45, 48) to WmoInfo("туман", FOG),
        listOf(51, 53, 55) to WmoInfo("морось", DRIZZLE),
        listOf(56, 57) to WmoInfo("ледяная морось", DRIZZLE, icing = true),
        listOf(61, 63, 65) to WmoInfo("дождь", RAIN),
        listOf(66, 67) to WmoInfo("ледяной дождь", RAIN, icing = true),
        listOf(71, 73, 75, 77) to WmoInfo("снег", SNOW),
        listOf(80, 81, 82) to WmoInfo("ливень", RAIN),
        listOf(85, 86) to WmoInfo("снегопад", SNOW),
        listOf(95, 96, 99) to WmoInfo("гроза", STORM),
    )

    @Test fun everyCodeFromTheTable() {
        for ((codes, expected) in table) for (code in codes) {
            assertEquals("code $code", expected, WmoCode.describe(code))
        }
    }

    @Test fun unknownCodeIsNotACrash() {
        assertEquals(UNKNOWN, WmoCode.describe(42).category)
    }
}
