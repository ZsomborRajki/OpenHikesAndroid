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
 * Every subject's watch is told of an opened warning, and of one downgraded below the grade that
 * interrupts, also a watch made later: after a process restart none remembers what an earlier one
 * announced. The last posted warning is kept in [store] for the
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

    /** Takes up what an earlier process kept, unless that is over: then its notification goes as well. */
    suspend fun restore(watches: Collection<WeatherAlertWatch>) {
        val kept = store.loadWarning() ?: return
        posted = kept
        if (!kept.warning.standsAt(clock.nowEpochMillis())) {
            withdraw()
        } else if (kept.isRead) {
            remember(kept.warning, watches)
        }
    }

    fun onPosted(warning: OpenedWeatherWarning) = keep(PostedWeatherWarning(warning))

    /** The hiker opened [warning]. Returns the revision still standing, by [readings] or its own end. */
    fun onOpened(
        warning: OpenedWeatherWarning,
        watches: Collection<WeatherAlertWatch>,
        readings: Collection<StoredWeatherReading>
    ): OpenedWeatherWarning? {
        // A saved tap can outlive both its original end and the forecast that extended it.
        val last = posted?.warning
        val matching = last?.takeIf {
            warning.id in it.issueIds &&
                it.severity.rank <= warning.severity.rank &&
                it.origin.covers(warning.origin.coordinate)
        }
        val current = matching?.takeIf { it.origin.checkedAtEpochMillis >= warning.origin.checkedAtEpochMillis }
            ?: warning
        remember(warning, watches)
        if (current.id != warning.id) remember(current, watches)
        val standing = current.takeIf { it.standsAt(clock.nowEpochMillis(), readings) }
        if (last == null || matching != null) {
            keep(standing?.let { PostedWeatherWarning(it, isRead = true) })
        }
        return standing
    }

    /**
     * Takes the notification down and forgets the warning once that is over: a later check of the
     * place it warns of no longer lists it, or only below the grade that interrupts, or it has ended.
     * An unread notification follows the update. An opened warning follows same-grade revisions
     * silently, so a restart uses the revised end without treating an upgrade as already read.
     */
    fun onChecked(reading: StoredWeatherReading, watches: Collection<WeatherAlertWatch>) {
        val last = posted ?: return
        val now = clock.nowEpochMillis()
        val current = last.warning.updatedBy(reading, now)
        if (!last.warning.standsAt(now, listOf(reading))) {
            withdraw()
        } else if (current.severity.rank < WeatherAlertPolicy.INTERRUPTION_THRESHOLD.rank) {
            // The milder part of a split names another issue: the severe part stays announced.
            if (last.warning.id in current.issueIds) lower(last.warning, current, watches)
            // Settled at its lower grade also with no hike under way, so an upgrade is news again.
            remember(current, watches)
            withdraw()
        } else if (!last.isRead) {
            follow(current)
        } else if (current.severity == last.warning.severity &&
            last.warning.id in current.issueIds &&
            watches.all { it.canInheritOpenedGrade(current.alert) }
        ) {
            keep(last.copy(warning = current))
            // A later issue may name only this replacement, even between hikes.
            if (current.id != last.warning.id) remember(current, watches)
        }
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

    /** The issues of [earlier] count as announced or opened at the grade of its update [current] only. */
    private fun lower(
        earlier: OpenedWeatherWarning,
        current: OpenedWeatherWarning,
        watches: Collection<WeatherAlertWatch>
    ) {
        val issueIds = earlier.issueIds + current.issueIds
        watches.forEach { it.forget(issueIds) }
        // In place, because [openedSince] counts them.
        val grade = current.severity
        opened.replaceAll { if (it.id in issueIds) it.copy(alert = it.alert.copy(severity = grade)) else it }
    }

    private fun remember(warning: OpenedWeatherWarning, watches: Collection<WeatherAlertWatch>) {
        openedCount += 1
        opened.addLast(warning)
        if (opened.size > WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT) opened.removeFirst()
        watches.forEach { it.opened(warning) }
    }

    private fun withdraw() {
        notifier.withdraw()
        keep(null)
    }

    private fun follow(current: OpenedWeatherWarning) {
        if (current == posted?.warning) return
        keep(PostedWeatherWarning(current))
        // On the repository's command loop, which a system call that throws must never stop.
        runCatching { notifier.update(current) }
    }

    private fun keep(next: PostedWeatherWarning?) {
        if (next == posted) return
        posted = next
        pendingSaves.trySend(next)
    }
}
