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
 */
class WeatherAlertWatch {
    private data class Mark(val alertId: String, val passId: String)

    private val announced = ArrayList<Mark>()

    val hasAnnounced: Boolean
        get() = announced.isNotEmpty()

    /**
     * Records newly qualifying severe alerts under [passId] and returns them worst-first.
     */
    fun observed(alerts: WeatherAlerts, passId: String = UUID.randomUUID().toString()): List<WeatherAlertSummary> {
        val worthSaying = unannounced(alerts)
        for (alert in worthSaying) {
            announced.add(Mark(alertId = alert.id, passId = passId))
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
        .filter { alert -> announced.none { it.alertId == alert.id } }
        .sortedByDescending { it.severity.rank }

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
