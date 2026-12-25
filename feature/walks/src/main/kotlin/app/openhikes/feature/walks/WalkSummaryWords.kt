package app.openhikes.feature.walks

import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.max

/**
 * What a walk's summary says in words that are worked out rather than written: the day it was
 * walked on, and the hours it ran over.
 */
internal object WalkSummaryWords {
    /** The day the walk began, in full, as the summary's heading: "Thursday, January 1, 2026". */
    fun day(startedAtEpochMillis: Long, locale: Locale, zoneId: ZoneId): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
            .withLocale(HikeMetricsFormatter.dateLocale(locale))
            .withZone(zoneId)
            .format(Instant.ofEpochMilli(startedAtEpochMillis))

    /**
     * The hours a walk ran over, for the line under its day: "8:12 AM – 10:44 AM", with the days as
     * well once it ended on another than it began on, where two times alone would read as a walk of
     * an hour or two.
     *
     * A walk a clock put back ended before it began: its start alone.
     */
    fun hours(
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        locale: Locale,
        zoneId: ZoneId,
        is24Hour: Boolean? = null
    ): String {
        val ended = max(startedAtEpochMillis, endedAtEpochMillis)
        val startDay = Instant.ofEpochMilli(startedAtEpochMillis).atZone(zoneId).toLocalDate()
        val endDay = Instant.ofEpochMilli(ended).atZone(zoneId).toLocalDate()
        val format: (Long) -> String = if (startDay == endDay) {
            { HikeMetricsFormatter.formatTimeOfDay(it, locale, zoneId, is24Hour) }
        } else {
            { HikeMetricsFormatter.formatDateTime(it, locale, zoneId, is24Hour) }
        }
        return if (ended == startedAtEpochMillis) {
            format(startedAtEpochMillis)
        } else {
            "${format(startedAtEpochMillis)} – ${format(ended)}"
        }
    }
}
