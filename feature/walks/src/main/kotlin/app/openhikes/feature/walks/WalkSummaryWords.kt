package app.openhikes.feature.walks

import app.openhikes.core.model.WordsLocale
import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * What a walk's summary says in words that are worked out rather than written: the day it was
 * walked on, and the hours it ran over.
 */
internal object WalkSummaryWords {
    /** The day the walk began, in full, as the summary's heading: "Thursday, January 1, 2026". */
    fun day(startedAtEpochMillis: Long, locale: Locale, zoneId: ZoneId): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
            .withLocale(WordsLocale.of(locale))
            .withZone(zoneId)
            .format(Instant.ofEpochMilli(startedAtEpochMillis))

    /**
     * The hours a walk ran over, for the line under its day: "8:12 AM – 10:44 AM", with the days as
     * well once it ended on another than it began on, where two times alone would read as a walk of
     * an hour or two.
     *
     * Only a nonpositive interval shows the start alone. A change of offset can
     * make the end look earlier even when the walk has a positive duration.
     */
    fun hours(
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        locale: Locale,
        zoneId: ZoneId,
        is24Hour: Boolean? = null
    ): String {
        if (endedAtEpochMillis <= startedAtEpochMillis) {
            return HikeMetricsFormatter.formatTimeOfDay(startedAtEpochMillis, locale, zoneId, is24Hour)
        }
        val (start, end) = timestamps(
            startedAtEpochMillis,
            endedAtEpochMillis,
            locale,
            zoneId,
            is24Hour,
            compact = true
        )
        return "$start – $end"
    }

    /** The detail rows always include dates. Both rows and heading show offsets only when they differ. */
    fun timestamps(
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        locale: Locale,
        zoneId: ZoneId,
        is24Hour: Boolean?,
        compact: Boolean = false
    ): Pair<String, String> {
        val start = Instant.ofEpochMilli(startedAtEpochMillis).atZone(zoneId)
        val end = Instant.ofEpochMilli(endedAtEpochMillis).atZone(zoneId)
        val timeOnly = compact && start.toLocalDate() == end.toLocalDate()
        val offsetFormat = if (start.offset != end.offset) {
            DateTimeFormatter.ofPattern("OOOO", WordsLocale.of(locale))
        } else {
            null
        }

        fun label(epochMillis: Long, offset: ZoneOffset): String {
            val text = if (timeOnly) {
                HikeMetricsFormatter.formatTimeOfDay(epochMillis, locale, zoneId, is24Hour)
            } else {
                HikeMetricsFormatter.formatDateTime(epochMillis, locale, zoneId, is24Hour)
            }
            return if (offsetFormat == null) text else "$text ${offsetFormat.format(offset)}"
        }
        return label(startedAtEpochMillis, start.offset) to label(endedAtEpochMillis, end.offset)
    }
}
