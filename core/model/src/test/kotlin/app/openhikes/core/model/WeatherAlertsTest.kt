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
        val checkedAt = now - 60_000L
        val ended = severe.copy(id = "ended", endsAtEpochMillis = now)
        val later = extreme.copy(endsAtEpochMillis = now + 1)
        val open = moderate.copy(endsAtEpochMillis = null)

        assertThat(WeatherAlerts.Active(listOf(ended, later, open)).standingAt(now, checkedAt))
            .isEqualTo(WeatherAlerts.Active(listOf(later, open)))
        assertThat(WeatherAlerts.Unavailable.standingAt(now, checkedAt)).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(WeatherAlerts.Clear.standingAt(now, checkedAt)).isEqualTo(WeatherAlerts.Clear)
    }

    @Test
    fun aReadingWhoseWarningsHaveAllEndedSinceIsNotCheckedRatherThanClear() {
        val ended = severe.copy(endsAtEpochMillis = now - 1)

        assertThat(WeatherAlerts.Active(listOf(ended)).standingAt(now, checkedAtEpochMillis = now - 60_000L)).isNull()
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
    fun aWarningListedPastItsEndIsDroppedOnceItsCheckIsOld() {
        val over = WeatherAlerts.Active(listOf(extreme.copy(endsAtEpochMillis = now - 60_000L)))

        assertThat(snapshot(over, capturedAt = now).standingAlertsAt(now + 1_799_999L)).isEqualTo(over)
        assertThat(snapshot(over, capturedAt = now).standingAlertsAt(now + 1_800_000L)).isNull()
    }

    @Test
    fun aCheckMadeByAFastClockKeepsItsTrueAgeOnceTheClockIsPutRight() {
        val day = 86_400_000L
        val reading = snapshot(WeatherAlerts.Clear, capturedAt = now)
            .copy(alertOrigin = WeatherAlertOrigin(boulder, now + day, clockAheadMillis = day))

        assertThat(reading.areAlertsStale(now + 1_799_999L)).isFalse()
        assertThat(reading.areAlertsStale(now + 1_800_000L)).isTrue()
    }

    @Test
    fun aCheckFromBeforeTheClockWasSetBackIsOlderThanAnyMadeSince() {
        val beforeSetBack = WeatherAlertOrigin(boulder, now + 3_600_000L)
        val sinceSetBack = WeatherAlertOrigin(boulder, now - 60_000L)
        val evenEarlier = WeatherAlertOrigin(boulder, now + 1_800_000L)

        assertThat(listOf(sinceSetBack, beforeSetBack, evenEarlier).sortedBy { it.recencyAt(now) })
            .containsExactly(evenEarlier, beforeSetBack, sinceSetBack).inOrder()
    }

    private val boulder = GeoCoordinate(40.015, -105.27)
    private val denver = GeoCoordinate(39.74, -104.99)
    private val nearBoulderEast = GeoCoordinate(40.015, -105.2653) // ~400 m east of boulder
    private val furtherEast = GeoCoordinate(40.015, -105.2606) // ~800 m east of boulder, ~400 m from nearBoulderEast

    @Test
    fun aFailedWarningCheckKeepsOnlyWarningsStillStandingAtTheSameLocation() {
        val standing = severe.copy(endsAtEpochMillis = now + 60_000L)
        val ended = extreme.copy(endsAtEpochMillis = now - 1)
        val checkedAt = now - 60_000L
        val previous = StoredWeatherReading(
            snapshot = snapshot(WeatherAlerts.Active(listOf(standing, ended)), capturedAt = checkedAt),
            subject = WeatherSubject.Me(boulder)
        )

        val unchecked = snapshot(alerts = null, capturedAt = now)
        val carried = unchecked.keepingStandingAlertsOf(previous, boulder, now)
        assertThat(carried.alerts).isEqualTo(WeatherAlerts.Active(listOf(standing)))
        assertThat(carried.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, checkedAt))

        // A checked answer always wins, even a quieter one, and stamps the new check origin.
        val checked = snapshot(WeatherAlerts.Clear, capturedAt = now)
        val cleared = checked.keepingStandingAlertsOf(previous, boulder, now)
        assertThat(cleared.alerts).isEqualTo(WeatherAlerts.Clear)
        assertThat(cleared.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, now))

        // An earlier all-clear or "not watched" is not repeated as if it had been checked again.
        val prevClear = StoredWeatherReading(snapshot(WeatherAlerts.Clear), WeatherSubject.Me(boulder))
        val prevUnavailable = StoredWeatherReading(snapshot(WeatherAlerts.Unavailable), WeatherSubject.Me(boulder))
        val prevEnded = StoredWeatherReading(
            snapshot(WeatherAlerts.Active(listOf(ended))),
            WeatherSubject.Me(boulder)
        )
        assertThat(unchecked.keepingStandingAlertsOf(prevClear, boulder, now).alerts).isNull()
        assertThat(unchecked.keepingStandingAlertsOf(prevUnavailable, boulder, now).alerts).isNull()
        assertThat(unchecked.keepingStandingAlertsOf(prevEnded, boulder, now).alerts).isNull()
        assertThat(unchecked.keepingStandingAlertsOf(null, boulder, now).alerts).isNull()
    }

    @Test
    fun aFailedWarningCheckNeverCarriesWarningsToAMateriallyDifferentPointOrDriftsAcrossHops() {
        val standing = severe.copy(endsAtEpochMillis = now + 3_600_000L)
        val checkedAt = now - 60_000L
        val atBoulder = StoredWeatherReading(
            snapshot = snapshot(WeatherAlerts.Active(listOf(standing)), capturedAt = checkedAt),
            subject = WeatherSubject.Me(boulder)
        )

        // Materially different point sharing the same "me" key -> unchecked, never A's alert.
        val atDenver = snapshot(alerts = null, capturedAt = now).keepingStandingAlertsOf(atBoulder, denver, now)
        assertThat(atDenver.alerts).isNull()
        assertThat(atDenver.alertOrigin).isNull()

        // First small hop (~400 m) keeps the warning AND its original origin at boulder.
        val firstHop = snapshot(alerts = null, capturedAt = now)
            .keepingStandingAlertsOf(atBoulder, nearBoulderEast, now)
        assertThat(firstHop.alerts).isEqualTo(WeatherAlerts.Active(listOf(standing)))
        assertThat(firstHop.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, checkedAt))

        // Second small hop (~400 m from firstHop, ~800 m from boulder) must not drift past 500 m.
        val storedFirstHop = StoredWeatherReading(firstHop, WeatherSubject.Me(nearBoulderEast))
        val secondHop = snapshot(alerts = null, capturedAt = now + 60_000L)
            .keepingStandingAlertsOf(storedFirstHop, furtherEast, now + 60_000L)
        assertThat(secondHop.alerts).isNull()
        assertThat(secondHop.alertOrigin).isNull()
    }

    @Test
    fun carriedWarningsKeepTheirOriginalCheckAgeForStaleness() {
        val twoHoursAgo = now - 2L * 3_600_000L
        val standing = severe.copy(endsAtEpochMillis = now + 3_600_000L)
        val aged = StoredWeatherReading(
            snapshot = snapshot(WeatherAlerts.Active(listOf(standing)), capturedAt = twoHoursAgo),
            subject = WeatherSubject.Me(boulder)
        )

        val carried = snapshot(alerts = null, capturedAt = now).keepingStandingAlertsOf(aged, boulder, now)
        assertThat(carried.alerts).isEqualTo(WeatherAlerts.Active(listOf(standing)))
        assertThat(carried.isStale(now)).isFalse()
        assertThat(carried.areAlertsStale(now)).isTrue()

        val tenMinutesAgo = now - 10L * 60_000L
        val fresh = StoredWeatherReading(
            snapshot = snapshot(WeatherAlerts.Active(listOf(standing)), capturedAt = tenMinutesAgo),
            subject = WeatherSubject.Me(boulder)
        )
        val carriedFresh = snapshot(alerts = null, capturedAt = now).keepingStandingAlertsOf(fresh, boulder, now)
        assertThat(carriedFresh.areAlertsStale(now)).isFalse()
    }

    @Test
    fun storedReadingSnapshotForStripsWarningsWhenViewedFromAnotherLocation() {
        val checkedAt = now - 60_000L
        val standing = severe.copy(endsAtEpochMillis = now + 3_600_000L)
        val stored = StoredWeatherReading(
            snapshot = snapshot(WeatherAlerts.Active(listOf(standing)), capturedAt = checkedAt),
            subject = WeatherSubject.Me(boulder)
        )

        val forSame = stored.snapshotFor(WeatherSubject.Me(boulder))
        assertThat(forSame.alerts).isEqualTo(WeatherAlerts.Active(listOf(standing)))
        assertThat(forSame.alertOrigin).isEqualTo(WeatherAlertOrigin(boulder, checkedAt))

        val forMoved = stored.snapshotFor(WeatherSubject.Me(denver))
        assertThat(forMoved.temperatureCelsius).isEqualTo(10.0)
        assertThat(forMoved.alerts).isNull()
        assertThat(forMoved.alertOrigin).isNull()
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
