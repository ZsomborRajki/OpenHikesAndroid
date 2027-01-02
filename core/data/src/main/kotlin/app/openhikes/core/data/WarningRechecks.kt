package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherReadingSource
import app.openhikes.core.model.WeatherRequestState
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Asks again for the warnings of a forecast that arrived while their check failed, and for nothing
 * else: the forecast is still fresh. [requestState] says when, on the ladder of a failed forecast.
 *
 * Used from [DefaultWeatherRepository]'s command loop alone.
 */
internal class WarningRechecks(
    private val readingSource: WeatherReadingSource,
    private val requestState: WeatherRequestState,
    private val clock: OpenHikesClock,
    private val policy: WeatherPollingPolicy
) {
    private val underWay = HashMap<String, Job>()

    fun onChecked(key: String, isAnswered: Boolean) =
        requestState.recordWarningCheck(key, isAnswered, clock.monotonicMillis(), policy)

    /** When [subject], whose forecast is [cached], is next to be asked about, or `null` while it is not. */
    fun nextMillis(subject: WeatherSubject, cached: StoredWeatherReading?): Long? =
        requestState.nextWarningCheckMillis(subject.key).takeIf { cached.isAbout(subject) }

    /** Asks where [subject] is now if that is due, and hands [onAnswer] the forecast [cached] with the answer. */
    fun askIfDue(
        subject: WeatherSubject,
        cached: StoredWeatherReading?,
        scope: CoroutineScope,
        onAnswer: (WeatherSubject, WeatherSnapshot) -> Unit
    ) {
        if (cached == null || !cached.isAbout(subject)) return
        if (!requestState.shouldRecheckWarnings(subject.key, clock.monotonicMillis())) return
        underWay.values.removeAll { it.isCompleted }
        underWay[subject.key] = scope.launch {
            onAnswer(cached.subject, readingSource.recheckWarnings(cached.snapshot, subject.coordinate))
        }
    }

    /** A forecast asked for brings its own check, which takes the place of one still out. */
    fun cancel(key: String) {
        underWay.remove(key)?.cancel()
    }

    /** Not for a subject that has moved on since its forecast: the one it owes there asks for both. */
    private fun StoredWeatherReading?.isAbout(subject: WeatherSubject): Boolean =
        this?.subject?.isSameWeatherLocationAs(subject) == true
}
