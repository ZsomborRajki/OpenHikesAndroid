package app.openhikes.core.data

import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertPolicy
import app.openhikes.core.model.WeatherAlertWatch
import app.openhikes.core.model.WeatherFocus
import app.openhikes.core.model.WeatherFocusState
import app.openhikes.core.model.WeatherSubject

/**
 * The warnings opened from their notification. Every subject's watch is told of them, also one made
 * later: after a process restart no watch remembers what an earlier one announced.
 */
internal class OpenedWeatherWarnings {
    private val opened = ArrayDeque<OpenedWeatherWarning>()

    fun add(warning: OpenedWeatherWarning, watches: Collection<WeatherAlertWatch>) {
        opened.addLast(warning)
        if (opened.size > WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT) opened.removeFirst()
        watches.forEach { it.opened(warning) }
    }

    fun newWatch(): WeatherAlertWatch = WeatherAlertWatch().also { opened.forEach(it::opened) }
}

/**
 * The focus that puts a forecast still holding [warning] in front, unchanged where one already is,
 * or `null` when none of [readings] holds it. [shown] is what the badge shows; a recording's pin
 * leaves only the hiker's own forecast to ask.
 */
internal fun WeatherFocusState.onForecastHolding(
    warning: OpenedWeatherWarning,
    shown: WeatherSubject?,
    readings: Map<String, StoredWeatherReading>,
    nowEpochMillis: Long
): WeatherFocusState? {
    fun StoredWeatherReading.holds() = snapshot.holdsWarning(warning, nowEpochMillis)
    val inFront = (subject ?: shown)?.let { readings[it.key] }?.takeIf { it.holds() }
    val holding = inFront ?: readings.values.lastOrNull { !isPinnedToHiker && it.holds() } ?: return null
    // A forecast restored at launch is shown without being the focus, which the hiker's position
    // takes as soon as it is known: right for their own forecast, but a trail's has to hold it.
    val isRestoredTrail = subject == null && holding.subject !is WeatherSubject.Me
    return if (inFront == null || isRestoredTrail) WeatherFocus.focus(this, holding.subject) else this
}
