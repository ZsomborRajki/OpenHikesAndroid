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
 * Authorities reissue a standing warning under a new identifier when they update it. An update
 * naming an earlier remembered warning in [WeatherAlertSummary.replacesIds] is compared against
 * the most recently recorded referenced issue in the chain: repeated or reduced grades stay quiet
 * and record the update's own severity so a later upgrade back to severe or extreme interrupts
 * once.
 */
class WeatherAlertWatch {
    private data class Mark(val alertId: String, val severity: WeatherAlertSeverity, val passId: String)

    private val announced = ArrayList<Mark>()

    val hasAnnounced: Boolean
        get() = announced.isNotEmpty()

    /**
     * Records newly qualifying severe alerts under [passId] and returns them worst-first.
     */
    fun observed(alerts: WeatherAlerts, passId: String = UUID.randomUUID().toString()): List<WeatherAlertSummary> {
        carryOver(alerts)
        val worthSaying = unannounced(alerts)
        for (alert in worthSaying) {
            announced.add(Mark(alertId = alert.id, severity = alert.severity, passId = passId))
        }
        val excess = announced.size - WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT
        if (excess > 0) {
            repeat(excess) { announced.removeAt(0) }
        }
        return worthSaying
    }

    /**
     * Retracts only the marks recorded by [passId] when posting a notification fails.
     */
    fun retract(passId: String) {
        announced.removeAll { it.passId == passId }
    }

    /**
     * Returns severe alerts not yet announced, ordered worst-first, without mutating state.
     */
    fun unannounced(alerts: WeatherAlerts): List<WeatherAlertSummary> = alerts.summaries
        .filter { it.severity.rank >= WeatherAlertPolicy.INTERRUPTION_THRESHOLD.rank }
        .filterNot(::isAlreadySaid)
        .sortedByDescending { it.severity.rank }

    /**
     * Marks a reissue of a remembered warning at the same grade or milder under its own severity
     * so it stays quiet on later polls and a subsequent upgrade is compared against this issue's
     * grade rather than an earlier, higher one in the chain.
     */
    private fun carryOver(alerts: WeatherAlerts) {
        for (alert in alerts.summaries.filter { alert -> announced.none { it.alertId == alert.id } }) {
            val superseded = supersededMark(alert)
            if (superseded != null && alert.severity.rank <= superseded.severity.rank) {
                announced.add(superseded.copy(alertId = alert.id, severity = alert.severity))
            }
        }
    }

    private fun isAlreadySaid(alert: WeatherAlertSummary): Boolean = announced.any { it.alertId == alert.id } ||
        supersededMark(alert)?.let { alert.severity.rank <= it.severity.rank } == true

    /**
     * Resolves which remembered issue [alert] supersedes when [WeatherAlertSummary.replacesIds]
     * names one or more earlier issues: the most recently recorded matching mark wins, so an
     * authority listing the full reference history compares against the latest seen grade in the
     * chain rather than an older ancestor.
     */
    private fun supersededMark(alert: WeatherAlertSummary): Mark? =
        announced.lastOrNull { it.alertId in alert.replacesIds }

    fun reset() {
        announced.clear()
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
