package app.machi.debug

import app.machi.scene.DayPhase
import app.machi.settings.DebugOverrides
import java.time.LocalDate

/**
 * "Прогнать все состояния": every row of the spec's "Погода → сцена" table as one or more
 * steps of 3 s. A step may first replay some history (weather, then the debug clock moves
 * on) — that is how the rows with memory are shown: snow staying near zero, snow leaving
 * after 3 warm hours, surfaces still wet 20 minutes after the rain.
 */
object DebugScenarios {

    /** Weather observed, then the debug clock moves on by [thenMs]. */
    data class HistoryPoint(val overrides: DebugOverrides, val thenMs: Long)

    data class Step(
        /** Table row it shows. */
        val row: String,
        val title: String,
        val overrides: DebugOverrides,
        val history: List<HistoryPoint> = emptyList(),
    )

    const val STEP_MS = 3_000L
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN

    private val SUMMER = LocalDate.of(2026, 7, 15)
    private val WINTER = LocalDate.of(2026, 1, 20)

    /** A clear summer midday: every step changes only what its row is about. */
    private val BASE = DebugOverrides(phase = DayPhase.DAY, wmo = 0, tempC = 24.0, cloudCover = 5, date = SUMMER)

    val steps: List<Step> = listOf(
        Step("Деревья: сезон", "Лето · ясный день", BASE),
        Step("Деревья: сезон", "Зима", BASE.copy(date = WINTER, tempC = 5.0)),
        Step("Деревья: сезон", "Весна", BASE.copy(date = LocalDate.of(2026, 5, 10), tempC = 17.0)),
        Step("Деревья: сезон", "Осень · сентябрь", BASE.copy(date = LocalDate.of(2026, 9, 5), tempC = 23.0)),
        Step("Деревья: сезон", "Осень · ноябрь", BASE.copy(date = LocalDate.of(2026, 11, 28), tempC = 11.0)),
        Step("Деревья: сакура", "Сакура", BASE.copy(date = LocalDate.of(2026, 4, 2), tempC = 15.0)),
        Step("Деревья: иней · Снег на крышах", "Иней, снег на крышах", BASE.copy(date = WINTER, tempC = -1.0)),
        Step("Снег везде", "Идёт снег", BASE.copy(date = WINTER, wmo = 73, tempC = -3.0)),
        Step(
            "Снег уходит (гистерезис)", "+1,5 °C через час: снег лежит",
            BASE.copy(date = WINTER, wmo = 3, tempC = 1.5),
            history = listOf(HistoryPoint(BASE.copy(date = WINTER, wmo = 73, tempC = -2.0), HOUR)),
        ),
        Step(
            "Снег уходит", "+4 °C три часа без снега: снега нет",
            BASE.copy(date = WINTER, wmo = 2, tempC = 4.0, cloudCover = null),
            history = listOf(
                HistoryPoint(BASE.copy(date = WINTER, wmo = 73, tempC = -2.0), 30 * MIN),
                HistoryPoint(BASE.copy(date = WINTER, wmo = 2, tempC = 4.0, cloudCover = null), 3 * HOUR),
            ),
        ),
        Step("Мокрые поверхности", "Дождь", BASE.copy(wmo = 63, tempC = 19.0, cloudCover = null)),
        Step(
            "Мокрые поверхности", "20 мин после дождя: ещё мокро",
            BASE.copy(wmo = 2, tempC = 19.0, cloudCover = 60),
            history = listOf(HistoryPoint(BASE.copy(wmo = 63, tempC = 19.0, cloudCover = null), 20 * MIN)),
        ),
        Step("Изморозь", "Ледяной дождь", BASE.copy(date = WINTER, wmo = 67, tempC = 0.5, cloudCover = null)),
        Step("Туман", "Туман", BASE.copy(wmo = 45, tempC = 14.0, cloudCover = null)),
        Step("Дымка", "Пасмурно · дымка", BASE.copy(wmo = 3, tempC = 18.0, cloudCover = null)),
        Step("Облачность", "Облачность 50 %", BASE.copy(wmo = 2, cloudCover = 50)),
        Step("Облачность", "Облачность 80 %", BASE.copy(wmo = 2, cloudCover = 80)),
        Step("Ночь", "Ночь", BASE.copy(phase = DayPhase.NIGHT, tempC = 20.0)),
        Step("Ночь", "Сумерки", BASE.copy(phase = DayPhase.DUSK, tempC = 22.0)),
        Step("Гроза", "Гроза", BASE.copy(wmo = 95, tempC = 23.0, cloudCover = null)),
    )
}
