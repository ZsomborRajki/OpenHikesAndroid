package app.openhikes.core.model

import java.util.UUID

/**
 * Threshold and memory cap for severe-weather interruption alerts.
 */
object WeatherAlertPolicy {
    val INTERRUPTION_THRESHOLD: WeatherAlertSeverity = WeatherAlertSeverity.SEVERE
    const val REMEMBERED_ALERT_LIMIT = 64
}

/**
 * Deduplicates severe-weather alert notifications per subject so an alert standing for hours
 * interrupts the hiker once instead of on every poll, while allowing failed posts to retract.
 *
 * Every observed issue, whatever its grade, is remembered with the grade the hiker's view of it is
 * settled at. Authorities reissue a standing warning under a new identifier when they update it,
 * naming earlier issues in [WeatherAlertSummary.replacesIds]. An update is compared with the
 * settled grade of the most recently first-observed issue it names, so an authority listing the
 * whole chain is compared with the latest grade, never an older ancestor's. Repeated or reduced
 * grades stay quiet and settle at the update's own grade, so a later upgrade reaching severe or
 * extreme interrupts once. An announcement is provisional until its pass is delivered: retracting
 * the pass puts the announced issue, and any quiet reissue that relied on it, back at the grade
 * settled before. Memory holds the [WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT] most recently
 * observed issues.
 */
class WeatherAlertWatch {
    /**
     * [settled] is the grade already conveyed, or not worth conveying, for this issue. While
     * [pendingPass] is undelivered, [fallback] is what [settled] reverts to if that pass retracts.
     */
    private data class Entry(
        val settled: WeatherAlertSeverity?,
        val firstSeen: Long,
        val pendingPass: String? = null,
        val fallback: WeatherAlertSeverity? = null
    )

    private val entries = LinkedHashMap<String, Entry>()
    private var observations = 0L

    /**
     * Records the alerts under [passId] and returns the newly reportable severe ones worst-first.
     */
    fun observed(alerts: WeatherAlerts, passId: String = UUID.randomUUID().toString()): List<WeatherAlertSummary> {
        val worthSaying = observe(alerts, passId, entries)
        val excess = entries.size - WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT
        if (excess > 0) {
            entries.keys.take(excess).forEach(entries::remove)
        }
        return worthSaying
    }

    /**
     * The hiker opened the notification of [warning], so it is announced at that grade even when this
     * watch never saw it: the process that posted it is gone, or it was raised over another subject.
     * An upgrade is still news.
     */
    fun opened(warning: OpenedWeatherWarning) = opened(warning.grade)

    fun opened(warning: WeatherIssueGrade) {
        val own = entries[warning.id]
        if (own?.settled != null && own.settled.rank > warning.severity.rank) return
        revised(warning)
    }

    /** A check can lower an issue's grade, unlike a late tap. Its first observation never moves. */
    fun revised(warning: WeatherIssueGrade) {
        val firstSeen = entries[warning.id]?.firstSeen ?: observations++
        entries[warning.id] = Entry(settled = warning.severity, firstSeen = firstSeen)
        if (entries.size > WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT) entries.remove(entries.keys.first())
    }

    /**
     * Whether [alert] can inherit an opened warning's grade. A split can merge back at that
     * grade yet upgrade the last part observed. Leave that announcement to its pass, including
     * any retry after a refusal.
     */
    fun canInheritOpenedGrade(alert: WeatherAlertSummary): Boolean {
        val basis = entries[alert.id] ?: supersededEntry(alert, entries) ?: return true
        val grade = basis.settled
        return basis.pendingPass == null && grade != null && grade.rank >= alert.severity.rank
    }

    /**
     * Forgets the issues [ids] of a warning that a check lists only below the grade that interrupts:
     * announced or opened before, its return to that grade is news.
     */
    fun forget(ids: Set<String>) {
        entries.keys.removeAll(ids)
    }

    /**
     * Retracts only the announcements recorded by [passId] when posting a notification fails.
     */
    fun retract(passId: String) {
        for (remembered in entries.entries) {
            val entry = remembered.value
            if (entry.pendingPass == passId) {
                remembered.setValue(entry.copy(settled = entry.fallback, pendingPass = null, fallback = null))
            }
        }
    }

    private fun observe(
        alerts: WeatherAlerts,
        passId: String?,
        into: LinkedHashMap<String, Entry>
    ): List<WeatherAlertSummary> {
        val worthSaying = ArrayList<WeatherAlertSummary>()
        for (alert in alerts.summaries) {
            val own = into.remove(alert.id)
            val basis = own ?: supersededEntry(alert, into)
            val settled = basis?.settled
            val firstSeen = own?.firstSeen ?: observations++
            val severity = alert.severity
            into[alert.id] = when {
                !severity.isInterrupting() -> Entry(severity, firstSeen)

                settled == null || severity.rank > settled.rank -> {
                    worthSaying.add(alert)
                    Entry(severity, firstSeen, pendingPass = passId, fallback = settled)
                }

                else -> Entry(
                    settled = severity,
                    firstSeen = firstSeen,
                    pendingPass = basis.pendingPass,
                    fallback = basis.fallback?.let { if (it.rank <= severity.rank) it else severity }
                )
            }
        }
        return worthSaying.sortedByDescending { it.severity.rank }
    }

    /** The most recently first-observed remembered issue [alert] names as superseded, if any. */
    private fun supersededEntry(alert: WeatherAlertSummary, from: Map<String, Entry>): Entry? = alert.replacesIds
        .filter { it != alert.id }
        .mapNotNull(from::get)
        .maxByOrNull { it.firstSeen }

    private fun WeatherAlertSeverity?.isInterrupting(): Boolean =
        this != null && rank >= WeatherAlertPolicy.INTERRUPTION_THRESHOLD.rank

    fun reset() {
        entries.clear()
    }
}

/**
 * Whether the hiker is actively out on a trail (recording or following) so severe-weather alerts
 * over that location may interrupt them.
 */
sealed interface WeatherAlertSession {
    data object Browsing : WeatherAlertSession

    data object Recording : WeatherAlertSession

    data class Walking(val hikeId: HikeId) : WeatherAlertSession

    fun covers(subject: WeatherSubject): Boolean = when (this) {
        Browsing -> false
        Recording -> subject is WeatherSubject.Me
        is Walking -> when (subject) {
            is WeatherSubject.Me -> true
            is WeatherSubject.Trail -> subject.hikeId == hikeId
            is WeatherSubject.Place -> false
        }
    }
}
