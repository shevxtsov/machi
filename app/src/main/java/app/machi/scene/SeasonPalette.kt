package app.machi.scene

import java.time.LocalDate
import java.time.MonthDay
import java.time.temporal.ChronoUnit

enum class Season { WINTER, SPRING, SUMMER, AUTUMN }

/**
 * Tree colours by date (pure). Seasons follow the calendar of the weather point's hemisphere:
 * in the south the trees live half a year later (July is winter, sakura blooms in October).
 *
 * - winter (Dec–Feb): muted olive; spring (Mar–May): light green; summer (Jun–Aug): saturated green;
 * - autumn (Sep–Nov): from yellow-green on 1 September to red on 30 November, smoothly by day;
 * - sakura materials are pink from 25 March to 15 April and like ordinary foliage otherwise;
 * - frost (cold weather) mixes 25% of a pale grey-blue into both.
 */
object SeasonPalette {
    val SAKURA_FROM: MonthDay = MonthDay.of(3, 25)
    val SAKURA_TO: MonthDay = MonthDay.of(4, 15)
    const val FROST_MIX = 0.25f

    /** The date "as the trees see it": the southern hemisphere is shifted by six months. */
    fun botanicalDate(date: LocalDate, latitude: Double): LocalDate =
        if (latitude < 0.0) date.plusMonths(6) else date

    fun season(botanical: LocalDate): Season = when (botanical.monthValue) {
        12, 1, 2 -> Season.WINTER
        3, 4, 5 -> Season.SPRING
        6, 7, 8 -> Season.SUMMER
        else -> Season.AUTUMN
    }

    fun isSakura(botanical: LocalDate): Boolean {
        val md = MonthDay.from(botanical)
        return !md.isBefore(SAKURA_FROM) && !md.isAfter(SAKURA_TO)
    }

    /** Ordinary foliage colour for the day (without frost). */
    fun foliage(botanical: LocalDate, palette: FoliagePalette): Rgb = when (season(botanical)) {
        Season.WINTER -> palette.winter
        Season.SPRING -> palette.spring
        Season.SUMMER -> palette.summer
        Season.AUTUMN -> palette.autumnEarly.lerp(palette.autumnLate, autumnProgress(botanical))
    }

    /** 0 on 1 September … 1 on 30 November. */
    fun autumnProgress(botanical: LocalDate): Float {
        val start = LocalDate.of(botanical.year, 9, 1)
        val end = LocalDate.of(botanical.year, 11, 30)
        val t = ChronoUnit.DAYS.between(start, botanical).toFloat() / ChronoUnit.DAYS.between(start, end).toFloat()
        return t.coerceIn(0f, 1f)
    }

    fun withFrost(c: Rgb, frost: Boolean, palette: FoliagePalette): Rgb =
        if (frost) c.lerp(palette.frost, FROST_MIX) else c
}
