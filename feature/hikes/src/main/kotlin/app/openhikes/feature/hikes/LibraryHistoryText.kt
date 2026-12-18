package app.openhikes.feature.hikes

import android.icu.text.DateFormat
import android.icu.text.DisplayContext
import android.icu.util.TimeZone
import android.icu.util.ULocale
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LibraryHistoryRowFigures
import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale

/** Month and year, the month in full. */
private const val MONTH_SKELETON = "yMMMM"

/**
 * Weekday, month and day, short. The month stays because a weekday and a day alone read as
 * "12 Sat" in some languages' patterns, and beside it the row reads on its own wherever the
 * header has scrolled to.
 */
private const val DAY_SKELETON = "MMMEd"

/** The whole date in words, which TalkBack reads out without its header. */
private const val SPOKEN_DAY_SKELETON = "yMMMMEEEEd"
private const val DRAWN_SEPARATOR = " · "
private const val SPOKEN_SEPARATOR = ", "
private const val MID_MONTH_DAY = 15
private const val NOON_HOUR = 12
private const val PERCENT_SCALE = 100.0

/**
 * The words of the library's *History*: a month's header, and what a row says under its trail's
 * name, drawn and spoken. Apart from the list, which only draws them, so they can be asserted
 * without a screen.
 *
 * Dates are in the hiker's language through ICU's skeletons, which put the day, the month and the
 * weekday in each language's own order and forms, rather than a pattern of the app's. They are
 * formatted at noon on a UTC calendar: [LibraryHistoryRowFigures] has already put each day in the
 * hiker's zone, and a calendar date has no zone of its own to move it out of.
 */
internal object LibraryHistoryText {
    /** "December 2026", "Dezember 2026", "Grudzień 2026": the month alone, opening a section. */
    fun monthTitle(yearMonth: YearMonth, locale: Locale): String {
        val format = DateFormat.getInstanceForSkeleton(MONTH_SKELETON, ULocale.forLocale(locale))
        format.timeZone = TimeZone.GMT_ZONE
        // A month standing alone starts a line, so a language that writes months small opens it big.
        format.setContext(DisplayContext.CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE)
        return format.format(noonOf(yearMonth.atDay(MID_MONTH_DAY)))
    }

    /** "Sat, Dec 12 · 8.2 km · 2h 10m". An activity with no time says none. */
    fun subtitle(figures: LibraryHistoryRowFigures, unit: DistanceUnit, locale: Locale): String {
        val parts = buildList {
            add(formatDay(figures.day, DAY_SKELETON, locale))
            add(HikeMetricsFormatter.formatDistance(figures.distanceMeters, unit, locale))
            figures.seconds?.let { add(HikeMetricsFormatter.formatDuration(it, locale)) }
        }
        return parts.joinToString(DRAWN_SEPARATOR)
    }

    /**
     * The same figures in words for TalkBack, with the whole date, and how much of its trail a walk
     * covered, which the row draws as a ring TalkBack does not read. [hiked] puts the percent into
     * the language's own words for it: "46% hiked".
     */
    fun spokenSubtitle(
        figures: LibraryHistoryRowFigures,
        unit: DistanceUnit,
        locale: Locale,
        hiked: (percent: String) -> String
    ): String {
        val parts = buildList {
            add(formatDay(figures.day, SPOKEN_DAY_SKELETON, locale))
            add(HikeMetricsFormatter.formatSpokenDistance(figures.distanceMeters, unit, locale))
            figures.seconds?.let { add(HikeMetricsFormatter.formatSpokenDuration(it, locale)) }
            figures.coveredPercent?.let { add(hiked(percentText(it, locale))) }
        }
        return parts.joinToString(SPOKEN_SEPARATOR)
    }

    /** The whole percent alone, in the language's digits, as the ring holds it: "46". */
    fun ringLabel(coveredPercent: Int, locale: Locale): String =
        HikeMetricsFormatter.formatCount(coveredPercent, locale)

    private fun percentText(coveredPercent: Int, locale: Locale): String =
        HikeMetricsFormatter.formatPercent(coveredPercent / PERCENT_SCALE, locale)

    private fun formatDay(day: LocalDate, skeleton: String, locale: Locale): String {
        val format = DateFormat.getInstanceForSkeleton(skeleton, ULocale.forLocale(locale))
        format.timeZone = TimeZone.GMT_ZONE
        return format.format(noonOf(day))
    }

    private fun noonOf(day: LocalDate): Date = Date.from(day.atTime(NOON_HOUR, 0).toInstant(ZoneOffset.UTC))
}
