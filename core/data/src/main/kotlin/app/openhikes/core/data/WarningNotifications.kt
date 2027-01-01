package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PostedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertOrigin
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
    /** Revisions change a grade in place. Only taps can silence a post already under way. */
    private data class Mark(val grade: WeatherIssueGrade, val openedAt: Int = 0)

    private var cleared: ClearedIssue? = null
    private val settled = linkedMapOf<String, Mark>()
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
        posted = store.loadWarning() ?: return
        val kept = refreshStanding(clock.nowEpochMillis()) ?: return
        if (kept.isRead) {
            kept.history.forEach { revise(it, watches) }
            if (kept.warning.grade !in kept.history) revise(kept.warning.grade, watches)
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
        val now = clock.nowEpochMillis()
        val last = refreshStanding(now)
        val matching = last?.forTap(warning)
        // A newer check can withdraw the opened branch before the end printed on the tap.
        if (cleared?.supersedes(warning, now) == true ||
            (matching == null && last?.hasSuperseded(warning, now) == true)
        ) {
            return null
        }
        val current = matching?.takeIf { it.origin.recencyAt(now) >= warning.origin.recencyAt(now) }
            ?: warning
        // An old tap on a branch must not undo a later downgrade.
        val revised = last?.history?.firstOrNull { it.id == warning.id }
        if (revised == null || revised == warning.grade) remember(warning.grade, watches)
        if (current.id != warning.id) remember(current.grade, watches)
        val standing = current.takeIf { it.standsAt(now, readings) }
        if (last == null || (!last.isRead && matching != null)) {
            keep(standing?.let { it.openedFrom(warning) })
        }
        return standing
    }

    /**
     * Takes the notification down and forgets the warning once that is over: a later check of the
     * place it warns of no longer lists it, or only below the grade that interrupts, or it has ended.
     * An unread notification follows the update. An opened warning silently follows revisions at
     * the same or a lower interrupting grade, so a restart knows the revised end and can announce
     * a return to the higher grade.
     */
    fun onChecked(reading: StoredWeatherReading, watches: Collection<WeatherAlertWatch>) {
        val last = posted ?: return
        val now = clock.nowEpochMillis()
        val listed = last.warning.isListedBy(reading, now)
        if (last.isRead && listed != null && followRead(last, reading, watches, now)) return
        val current = last.warning.updatedBy(reading, now)
        if (listed == null) {
            refreshStanding(now)
        } else if (!listed) {
            keep(null, reading)
        } else if (current.severity.rank < WeatherAlertPolicy.INTERRUPTION_THRESHOLD.rank) {
            // The milder part of a split names another issue: the severe part stays announced.
            if (last.warning.id in current.issueIds) lower(last.warning, current, watches)
            // Settled at its lower grade also with no hike under way, so an upgrade is news again.
            revise(current.grade, watches)
            keep(null, reading)
        } else if (!last.isRead) {
            follow(current)
        } else {
            // Only a pending upgrade remains. A previously saved sibling is no longer listed.
            keep(last.copy(survivor = null, openedBranch = emptyList()))
        }
    }

    /** A sibling can outlive the issue we followed and name only its own immediate predecessor. */
    private fun followRead(
        last: PostedWeatherWarning,
        reading: StoredWeatherReading,
        watches: Collection<WeatherAlertWatch>,
        now: Long
    ): Boolean {
        val history = last.history.ifEmpty { listOf(last.warning.grade) }.associateBy { it.id }.toMutableMap()
        val parents = last.parents.orEmpty().toMutableMap()
        val earlier = last.warning.issueIds
        val standing = mutableListOf<WeatherAlertSummary>()
        // Browsing has no interrupting watch. Use the same first-observed order as a new outing.
        val observers = watches.ifEmpty { listOf(newWatch()) }
        for (part in reading.snapshot.standingAlertsAt(now)?.summaries.orEmpty()) {
            val related = part.id in history || part.replacesIds.any { it in history || it in earlier }
            val interrupts = part.severity.rank >= WeatherAlertPolicy.INTERRUPTION_THRESHOLD.rank
            val upgrade = part.severity.rank > last.warning.severity.rank ||
                (interrupts && observers.any { !it.canInheritOpenedGrade(part) })
            if (!related || upgrade) continue
            parents[part.id] = parents[part.id].orEmpty() + part.replacesIds
            val grade = WeatherIssueGrade(part.id, part.severity)
            if (history.put(part.id, grade) != grade) revise(grade, observers)
            if (interrupts) standing.add(part)
        }
        if (standing.isEmpty()) return false
        val checkedAt = checkNotNull(reading.effectiveAlertOrigin).checkedAtEpochMillis
        keep(last.following(standing, checkedAt, history, parents))
        return true
    }

    fun newWatch(): WeatherAlertWatch = WeatherAlertWatch().also { watch ->
        val history = posted?.takeIf { it.isRead }?.history.orEmpty()
        val ids = history.mapTo(mutableSetOf()) { it.id }
        settled.filterKeys { it !in ids }.values.forEach { watch.revised(it.grade) }
        history.forEach(watch::revised)
    }

    /**
     * Whether [alert], or an issue it updates, was opened at its grade or a worse one after the first
     * [earlierCount]: an announcement raised before that is no news any more. What was opened earlier
     * is the watches' to judge, which know the order of the issues.
     */
    fun openedSince(earlierCount: Int, alert: WeatherAlertSummary): Boolean = settled.values.any { mark ->
        mark.openedAt > earlierCount &&
            (mark.grade.id == alert.id || mark.grade.id in alert.replacesIds) &&
            mark.grade.severity.rank >= alert.severity.rank
    }

    /** The issues of [earlier] count as announced or opened at the grade of its update [current] only. */
    private fun lower(
        earlier: OpenedWeatherWarning,
        current: OpenedWeatherWarning,
        watches: Collection<WeatherAlertWatch>
    ) {
        val issueIds = earlier.issueIds + current.issueIds
        watches.forEach { it.forget(issueIds) }
        settled.replaceAll { id, mark ->
            if (id in issueIds) Mark(mark.grade.copy(severity = current.severity)) else mark
        }
    }

    private fun remember(warning: WeatherIssueGrade, watches: Collection<WeatherAlertWatch>) {
        val prior = settled[warning.id]
        if (prior == null || prior.grade.severity.rank <= warning.severity.rank) {
            openedCount += 1
            record(Mark(warning, openedCount))
        }
        watches.forEach { it.opened(warning) }
    }

    private fun revise(warning: WeatherIssueGrade, watches: Collection<WeatherAlertWatch>) {
        record(Mark(warning))
        watches.forEach { it.revised(warning) }
    }

    private fun record(mark: Mark) {
        settled[mark.grade.id] = mark
        if (settled.size > WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT) settled.remove(settled.keys.first())
    }

    private fun refreshStanding(now: Long): PostedWeatherWarning? {
        val standing = posted?.standingAt(now)
        keep(standing)
        return standing
    }

    private fun follow(current: OpenedWeatherWarning) {
        if (current == posted?.warning) return
        keep(PostedWeatherWarning(current))
        // On the repository's command loop, which a system call that throws must never stop.
        runCatching { notifier.update(current) }
    }

    private fun keep(next: PostedWeatherWarning?, withdrawnBy: StoredWeatherReading? = null) {
        val last = posted
        if (next == last) return
        if (next == null && last != null) {
            val check = withdrawnBy?.effectiveAlertOrigin ?: last.warning.origin
            cleared = ClearedIssue(last.history.firstOrNull()?.id ?: last.warning.id, check.checkedAtEpochMillis)
            notifier.withdraw()
        }
        posted = next
        pendingSaves.trySend(next)
    }
}

private fun OpenedWeatherWarning.openedFrom(tap: OpenedWeatherWarning): PostedWeatherWarning {
    val grades = if (id == tap.id) listOf(grade) else listOf(tap.grade, grade)
    val links = if (id == tap.id) emptyMap() else mapOf(id to setOf(tap.id))
    return PostedWeatherWarning(this, isRead = true, history = grades, parents = links)
}

// A saved activity can replay a tap after this process deleted the warning. Keep just the
// last cleared issue and its check time in memory, never its place, summary or history.
private data class ClearedIssue(val id: String, val checkedAt: Long) {
    fun supersedes(tap: OpenedWeatherWarning, now: Long) =
        id == tap.id && WeatherAlertOrigin.recency(checkedAt, now) > tap.origin.recencyAt(now)
}
