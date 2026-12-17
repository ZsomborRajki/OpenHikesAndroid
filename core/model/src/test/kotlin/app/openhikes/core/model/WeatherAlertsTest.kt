package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WeatherAlertsTest {
    private val now = 1_750_000_000_000L
    private val severe =
        WeatherAlertSummary("a3", "Severe Storm", WeatherAlertSeverity.SEVERE, "https://example.com", "Met")
    private val extreme =
        WeatherAlertSummary("a4", "Extreme Flood", WeatherAlertSeverity.EXTREME, "https://example.com", "Met")
    private val moderate =
        WeatherAlertSummary("a2", "Moderate", WeatherAlertSeverity.MODERATE, "https://example.com", "Met")

    @Test
    fun standingAlertsDropWarningsTheAuthoritySaidHaveEnded() {
        val ended = severe.copy(id = "ended", endsAtEpochMillis = now)
        val later = extreme.copy(endsAtEpochMillis = now + 1)
        val open = moderate.copy(endsAtEpochMillis = null)

        assertThat(WeatherAlerts.Active(listOf(ended, later, open)).standingAt(now))
            .isEqualTo(WeatherAlerts.Active(listOf(later, open)))
        assertThat(WeatherAlerts.Active(listOf(ended)).standingAt(now)).isEqualTo(WeatherAlerts.Clear)
        assertThat(WeatherAlerts.Unavailable.standingAt(now)).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(WeatherAlerts.Clear.standingAt(now)).isEqualTo(WeatherAlerts.Clear)
    }

    @Test
    fun aFailedWarningCheckKeepsOnlyWarningsStillStanding() {
        val standing = severe.copy(endsAtEpochMillis = now + 60_000L)
        val ended = extreme.copy(endsAtEpochMillis = now - 1)
        val previous = snapshot(WeatherAlerts.Active(listOf(standing, ended)))

        val unchecked = snapshot(alerts = null)
        assertThat(unchecked.keepingStandingAlertsOf(previous, now).alerts)
            .isEqualTo(WeatherAlerts.Active(listOf(standing)))

        // A checked answer always wins, even a quieter one.
        val checked = snapshot(WeatherAlerts.Clear)
        assertThat(checked.keepingStandingAlertsOf(previous, now).alerts).isEqualTo(WeatherAlerts.Clear)

        // An earlier all-clear or "not watched" is not repeated as if it had been checked again.
        assertThat(unchecked.keepingStandingAlertsOf(snapshot(WeatherAlerts.Clear), now).alerts).isNull()
        assertThat(unchecked.keepingStandingAlertsOf(snapshot(WeatherAlerts.Unavailable), now).alerts).isNull()
        assertThat(unchecked.keepingStandingAlertsOf(snapshot(WeatherAlerts.Active(listOf(ended))), now).alerts)
            .isNull()
        assertThat(unchecked.keepingStandingAlertsOf(null, now).alerts).isNull()
    }

    private fun snapshot(alerts: WeatherAlerts?): WeatherSnapshot = WeatherSnapshot(
        icon = null,
        temperatureCelsius = 10.0,
        conditionCode = null,
        isDaylight = null,
        capturedAtEpochMillis = now,
        conditions = WeatherConditions(),
        alerts = alerts
    )
}
