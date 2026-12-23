package app.openhikes.feature.hikes

import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** What a hike's details say in words that are worked out rather than written. */
internal object HikeDetailWords {
    /**
     * The day and the hours a hike ran between, by its line's clock ([statistics]): "Dec 13, 2026,
     * 9:12 AM – 11:40 AM", with both days once it ended on another than it began on, and the day and
     * that moment for a line with a single one.
     *
     * The hike's day alone for a line with no clock, and until the line has been read.
     */
    fun whenHiked(
        dateEpochMillis: Long,
        statistics: HikeRouteStatistics?,
        locale: Locale,
        zoneId: ZoneId,
        is24Hour: Boolean? = null
    ): String {
        val started = statistics?.startEpochMillis
            ?: return HikeMetricsFormatter.formatDate(dateEpochMillis, locale, zoneId)
        val start = HikeMetricsFormatter.formatDateTime(started, locale, zoneId, is24Hour)
        val ended = statistics.endEpochMillis
        return when {
            ended == null || ended <= started -> start
            started.dayIn(zoneId) == ended.dayIn(zoneId) ->
                "$start – ${HikeMetricsFormatter.formatTimeOfDay(ended, locale, zoneId, is24Hour)}"
            else -> "$start – ${HikeMetricsFormatter.formatDateTime(ended, locale, zoneId, is24Hour)}"
        }
    }

    private fun Long.dayIn(zoneId: ZoneId) = Instant.ofEpochMilli(this).atZone(zoneId).toLocalDate()
}
