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
    fun standingAlertsDropWarningsTheAuthoritySaidHaveEndedSinceTheReading() {
        val capturedAt = now - 60_000L
        val ended = severe.copy(id = "ended", endsAtEpochMillis = now)
        val later = extreme.copy(endsAtEpochMillis = now + 1)
        val open = moderate.copy(endsAtEpochMillis = null)

        assertThat(WeatherAlerts.Active(listOf(ended, later, open)).standingAt(now, capturedAt))
            .isEqualTo(WeatherAlerts.Active(listOf(later, open)))
        assertThat(WeatherAlerts.Unavailable.standingAt(now, capturedAt)).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(WeatherAlerts.Clear.standingAt(now, capturedAt)).isEqualTo(WeatherAlerts.Clear)
    }

    @Test
    fun aReadingWhoseWarningsHaveAllEndedSinceIsNotCheckedRatherThanClear() {
        val ended = severe.copy(endsAtEpochMillis = now - 1)

        assertThat(WeatherAlerts.Active(listOf(ended)).standingAt(now, capturedAtEpochMillis = now - 60_000L)).isNull()
        assertThat(snapshot(WeatherAlerts.Active(listOf(ended)), capturedAt = now - 60_000L).standingAlertsAt(now))
            .isNull()
    }

    @Test
    fun aWarningAlreadyEndedByThisClockWhenItWasFetchedIsKeptBecauseTheClockIsWrong() {
        // The phone's clock runs a day fast: NWS listed the warning as standing, so it still stands.
        val dayFast = now + 86_400_000L
        val standing = extreme.copy(endsAtEpochMillis = now + 3_600_000L)
        val reading = snapshot(WeatherAlerts.Active(listOf(standing)), capturedAt = dayFast)

        assertThat(reading.standingAlertsAt(dayFast + 60_000L)).isEqualTo(WeatherAlerts.Active(listOf(standing)))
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

    private fun snapshot(alerts: WeatherAlerts?, capturedAt: Long = now - 60_000L): WeatherSnapshot = WeatherSnapshot(
        icon = null,
        temperatureCelsius = 10.0,
        conditionCode = null,
        isDaylight = null,
        capturedAtEpochMillis = capturedAt,
        conditions = WeatherConditions(),
        alerts = alerts
    )
}
