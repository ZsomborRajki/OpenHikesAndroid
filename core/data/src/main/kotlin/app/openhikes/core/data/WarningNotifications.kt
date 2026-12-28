package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PostedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertPolicy
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlertWatch
import app.openhikes.core.model.WeatherIssueGrade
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
    private val opened = ArrayDeque<WeatherIssueGrade>()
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
            kept.history.forEach { remember(it, watches) }
            if (kept.warning.grade !in kept.history) remember(kept.warning.grade, watches)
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
        val last = posted
        val matching = last?.takeIf { it.matchesTap(warning) }?.warning
        val current = matching?.takeIf { it.origin.checkedAtEpochMillis >= warning.origin.checkedAtEpochMillis }
            ?: warning
        remember(warning.grade, watches)
        if (current.id != warning.id) remember(current.grade, watches)
        val standing = current.takeIf { it.standsAt(clock.nowEpochMillis(), readings) }
        if (last == null || matching != null) {
            keep(standing?.let { last?.copy(warning = it, isRead = true) ?: PostedWeatherWarning(it, isRead = true) })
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
            remember(current.grade, watches)
            withdraw()
        } else if (!last.isRead) {
            follow(current)
        } else if (current.severity == last.warning.severity && last.warning.id in current.issueIds) {
            followRead(last, current, reading, watches.ifEmpty { listOf(newWatch()) })
        }
    }

    /** Browsing has no interrupting watch. Preserve the same split order for the next outing. */
    private fun followRead(
        last: PostedWeatherWarning,
        current: OpenedWeatherWarning,
        reading: StoredWeatherReading,
        watches: Collection<WeatherAlertWatch>
    ) {
        val now = clock.nowEpochMillis()
        if (last.warning.isListedBy(reading, now) != true) return
        if (watches.any { !it.canInheritOpenedGrade(current.alert) }) return
        val history = last.history.ifEmpty { listOf(last.warning.grade) }.associateBy { it.id }.toMutableMap()
        // Each branch can name only its immediate predecessor. Follow settled branches in the
        // authority’s order, leaving genuine upgrades to their notification pass and any retry.
        val earlier = last.warning.issueIds
        for (part in reading.snapshot.standingAlertsAt(now)?.summaries.orEmpty()) {
            val related = part.id in history || part.replacesIds.any { it in history || it in earlier }
            val interrupts = part.severity.rank >= WeatherAlertPolicy.INTERRUPTION_THRESHOLD.rank
            if (!related || (interrupts && watches.any { !it.canInheritOpenedGrade(part) })) continue
            val grade = WeatherIssueGrade(part.id, part.severity)
            if (history.put(part.id, grade) != grade) remember(grade, watches)
        }
        // Evicting the standing issue would restore it *after* a newer branch, reversing a merge.
        val excess = history.size - WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT
        if (excess > 0) history.keys.filterNot { it == current.id }.take(excess).forEach(history::remove)
        keep(last.copy(warning = current, history = history.values.toList()))
    }

    fun newWatch(): WeatherAlertWatch = WeatherAlertWatch().also { watch ->
        // A long run of milder revisions can also push the standing issue out of the tap log.
        val standing = posted?.takeIf { it.isRead }?.warning
        if (standing != null && opened.none { it.id == standing.id }) {
            watch.opened(standing)
            opened.takeLast(WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT - 1).forEach(watch::opened)
        } else {
            opened.forEach(watch::opened)
        }
    }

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
        opened.replaceAll { if (it.id in issueIds) it.copy(severity = grade) else it }
    }

    private fun remember(warning: WeatherIssueGrade, watches: Collection<WeatherAlertWatch>) {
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
