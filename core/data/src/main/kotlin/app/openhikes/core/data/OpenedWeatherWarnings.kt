package app.openhikes.core.data

import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertPolicy
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlertWatch

/**
 * The warnings opened from their notification. Every subject's watch is told of them, also one made
 * later: after a process restart no watch remembers what an earlier one announced.
 */
internal class OpenedWeatherWarnings {
    private val opened = ArrayDeque<OpenedWeatherWarning>()

    /** How many were opened so far, for [includesSince]. */
    var count = 0
        private set

    fun add(warning: OpenedWeatherWarning, watches: Collection<WeatherAlertWatch>) {
        count += 1
        opened.addLast(warning)
        if (opened.size > WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT) opened.removeFirst()
        watches.forEach { it.opened(warning) }
    }

    fun newWatch(): WeatherAlertWatch = WeatherAlertWatch().also { opened.forEach(it::opened) }

    /**
     * Whether [alert], or an issue it updates, was opened at its grade or a worse one after the first
     * [earlierCount]: an announcement raised before that is no news any more. What was opened earlier
     * is the watches' to judge, which know the order of the issues.
     */
    fun includesSince(earlierCount: Int, alert: WeatherAlertSummary): Boolean = opened
        .takeLast((count - earlierCount).coerceAtMost(opened.size))
        .any { (it.id == alert.id || it.id in alert.replacesIds) && it.severity.rank >= alert.severity.rank }
}
