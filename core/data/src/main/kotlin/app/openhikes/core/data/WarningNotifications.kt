package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PostedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertPolicy
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlertWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * What became of the warnings [DefaultWeatherRepository] announced: which were opened from their
 * notification, and the one notification that may still be up.
 *
 * Every subject's watch is told of an opened warning, also one made later: after a process restart no
 * watch remembers what an earlier one announced. The last posted warning is kept in [store] for the
 * same reason. Used from the repository's command loop alone.
 */
internal class WarningNotifications(
    private val notifier: WeatherAlertNotifier,
    private val store: WeatherReadingStore,
    private val clock: OpenHikesClock
) {
    private val opened = ArrayDeque<OpenedWeatherWarning>()
    private var posted: PostedWeatherWarning? = null
    private val pendingSaves = Channel<PostedWeatherWarning?>(Channel.CONFLATED)

    /** How many were opened so far, for [openedSince]. */
    var openedCount = 0
        private set

    /** Writes every change to [store], for as long as [scope] lives. */
    fun saveChangesIn(scope: CoroutineScope) {
        scope.launch { pendingSaves.drainInto(store::saveWarning) }
    }

    /** Takes up what an earlier process kept, unless that is over. */
    suspend fun restore(watches: Collection<WeatherAlertWatch>) {
        val kept = store.loadWarning() ?: return
        posted = kept
        if (!kept.warning.standsAt(clock.nowEpochMillis())) {
            keep(null)
        } else if (kept.isRead) {
            remember(kept.warning, watches)
        }
    }

    fun onPosted(warning: OpenedWeatherWarning) = keep(PostedWeatherWarning(warning))

    /** The hiker opened [warning]. Answers whether it still stands, by [readings] or its own end. */
    fun onOpened(
        warning: OpenedWeatherWarning,
        watches: Collection<WeatherAlertWatch>,
        readings: Collection<StoredWeatherReading>
    ): Boolean {
        remember(warning, watches)
        val stands = warning.standsAt(clock.nowEpochMillis(), readings)
        val last = posted?.warning
        if (last == null || last.id == warning.id) {
            keep(if (stands) PostedWeatherWarning(warning, isRead = true) else null)
        }
        return stands
    }

    /**
     * Takes the notification down once a later check of the place it warns of no longer lists the
     * warning, and forgets a warning that is over.
     */
    fun onChecked(reading: StoredWeatherReading) {
        val warning = posted?.warning ?: return
        val now = clock.nowEpochMillis()
        if (warning.isListedBy(reading, now) == false) notifier.withdraw()
        if (!warning.standsAt(now, listOf(reading))) keep(null)
    }

    fun newWatch(): WeatherAlertWatch = WeatherAlertWatch().also { opened.forEach(it::opened) }

    /**
     * Whether [alert], or an issue it updates, was opened at its grade or a worse one after the first
     * [earlierCount]: an announcement raised before that is no news any more. What was opened earlier
     * is the watches' to judge, which know the order of the issues.
     */
    fun openedSince(earlierCount: Int, alert: WeatherAlertSummary): Boolean = opened
        .takeLast((openedCount - earlierCount).coerceAtMost(opened.size))
        .any { (it.id == alert.id || it.id in alert.replacesIds) && it.severity.rank >= alert.severity.rank }

    private fun remember(warning: OpenedWeatherWarning, watches: Collection<WeatherAlertWatch>) {
        openedCount += 1
        opened.addLast(warning)
        if (opened.size > WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT) opened.removeFirst()
        watches.forEach { it.opened(warning) }
    }

    private fun keep(next: PostedWeatherWarning?) {
        if (next == posted) return
        posted = next
        pendingSaves.trySend(next)
    }
}
