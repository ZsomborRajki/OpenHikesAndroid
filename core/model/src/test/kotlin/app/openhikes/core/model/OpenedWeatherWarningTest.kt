package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenedWeatherWarningTest {
    private val checkedAt = 1_750_000_000_000L
    private val later = checkedAt + 600_000L
    private val here = GeoCoordinate(40.0, -105.28)
    private val storm = WeatherAlertSummary(
        id = "storm-1",
        summary = "Severe Thunderstorm Warning",
        severity = WeatherAlertSeverity.SEVERE,
        detailsUrl = "https://forecast.weather.gov",
        source = "NWS Denver CO",
        endsAtEpochMillis = checkedAt + 3_600_000L
    )
    private val warning = OpenedWeatherWarning(storm, WeatherAlertOrigin(here, checkedAt), "Flatirons")

    private fun reading(alerts: WeatherAlerts?, at: Long, coordinate: GeoCoordinate = here) = StoredWeatherReading(
        snapshot = WeatherSnapshot(
            icon = null,
            temperatureCelsius = 12.0,
            conditionCode = null,
            isDaylight = true,
            capturedAtEpochMillis = at,
            conditions = WeatherConditions(),
            alerts = alerts
        ),
        subject = WeatherSubject.Me(coordinate)
    )

    @Test
    fun anEarlierTapOnlyMatchesARevisionAtItsPlaceAndNoHigherGrade() {
        val latest = warning.copy(alert = storm.copy(id = "storm-3", replacesIds = listOf("storm-2")))
        val posted = PostedWeatherWarning(latest, isRead = true, history = listOf(warning.grade, latest.grade))
        assertThat(posted.matchesTap(warning)).isTrue()
        val away = here.copy(latitude = here.latitude + 0.01)
        assertThat(posted.matchesTap(warning.copy(origin = WeatherAlertOrigin(away, checkedAt)))).isFalse()
        val milder = warning.copy(alert = storm.copy(severity = WeatherAlertSeverity.MODERATE))
        assertThat(posted.matchesTap(milder)).isFalse()
    }

    @Test
    fun onlyANewerAnsweredCheckOfTheSamePlaceHasASay() {
        assertThat(warning.isListedBy(reading(WeatherAlerts.Clear, later), later)).isFalse()
        assertThat(warning.isListedBy(reading(WeatherAlerts.Active(listOf(storm)), later), later)).isTrue()
        val update = storm.copy(id = "storm-2", replacesIds = listOf("storm-1"))
        assertThat(warning.isListedBy(reading(WeatherAlerts.Active(listOf(update)), later), later)).isTrue()
        val other = storm.copy(id = "flood-1")
        assertThat(warning.isListedBy(reading(WeatherAlerts.Active(listOf(other)), later), later)).isFalse()

        assertThat(warning.isListedBy(reading(null, later), later)).isNull()
        assertThat(warning.isListedBy(reading(WeatherAlerts.Unavailable, later), later)).isNull()
        assertThat(warning.isListedBy(reading(WeatherAlerts.Clear, checkedAt - 1), later)).isNull()
        val away = GeoCoordinate(here.latitude + 0.01, here.longitude)
        assertThat(warning.isListedBy(reading(WeatherAlerts.Clear, later, away), later)).isNull()
    }

    @Test
    fun itStandsUntilItsEndUnlessTheNewestCheckThereSaysOtherwise() {
        val end = checkNotNull(storm.endsAtEpochMillis)
        assertThat(warning.standsAt(end - 1)).isTrue()
        assertThat(warning.standsAt(end)).isFalse()

        val listed = reading(WeatherAlerts.Active(listOf(storm)), later)
        val cleared = reading(WeatherAlerts.Clear, later + 1)
        assertThat(warning.standsAt(later + 1, listOf(cleared, listed))).isFalse()
        val extended = storm.copy(id = "storm-2", replacesIds = listOf("storm-1"), endsAtEpochMillis = end + 1)
        assertThat(warning.standsAt(end, listOf(reading(WeatherAlerts.Active(listOf(extended)), later)))).isTrue()
    }

    @Test
    fun aWarningWithNoEndCountsForADay() {
        val day = 86_400_000L
        val undated = warning.copy(alert = storm.copy(endsAtEpochMillis = null))
        assertThat(undated.standsAt(checkedAt + day - 1)).isTrue()
        assertThat(undated.standsAt(checkedAt + day)).isFalse()
    }

    @Test
    fun aWarningListedPastItsEndStandsOnlyWhileItsCheckIsFresh() {
        val halfHour = 1_800_000L
        val over = warning.copy(alert = storm.copy(endsAtEpochMillis = checkedAt - 1))
        assertThat(over.standsAt(checkedAt + halfHour - 1)).isTrue()
        assertThat(over.standsAt(checkedAt + halfHour)).isFalse()
    }

    @Test
    fun aWarningCheckedByAFastClockStandsUntilItsEndByThatClockAndByOnePutRight() {
        val ahead = 7_200_000L
        val end = checkNotNull(storm.endsAtEpochMillis)
        val fast = warning.copy(origin = WeatherAlertOrigin(here, checkedAt + ahead, clockAheadMillis = ahead))

        assertThat(fast.standsAt(end + ahead - 1)).isTrue()
        assertThat(fast.standsAt(end + ahead)).isFalse()
        assertThat(fast.standsAt(end - 1)).isTrue()
        assertThat(fast.standsAt(end)).isFalse()
    }

    @Test
    fun itBecomesTheUpdateThatACheckOfItsPlaceLists() {
        val end = checkNotNull(storm.endsAtEpochMillis)
        val update = storm.copy(id = "storm-2", replacesIds = listOf("storm-1"), endsAtEpochMillis = end - 1)
        // The place stays where the warning was raised; only the time is the check's.
        val nearby = here.copy(latitude = here.latitude + 0.0027)
        val listed = reading(WeatherAlerts.Active(listOf(update)), later, nearby)
        assertThat(warning.updatedBy(listed, later))
            .isEqualTo(OpenedWeatherWarning(update, WeatherAlertOrigin(here, later), "Flatirons"))

        val sameIssue = storm.copy(endsAtEpochMillis = end + 1)
        val prolonged = warning.updatedBy(reading(WeatherAlerts.Active(listOf(sameIssue)), later), later)
        assertThat(prolonged.endEpochMillis).isEqualTo(end + 1)

        // Of several updates, the worst, and of equals the one that lasts longest.
        val longer = update.copy(id = "storm-3", endsAtEpochMillis = end)
        val advisory = update.copy(id = "wind-1", severity = WeatherAlertSeverity.MODERATE, endsAtEpochMillis = null)
        val split = reading(WeatherAlerts.Active(listOf(advisory, longer, update)), later)
        val followed = warning.updatedBy(split, later)
        assertThat(followed.alert).isEqualTo(longer)

        // The other one replaced the same warning, so it takes over when the followed one is gone.
        val evenLater = later + 1
        val survivor = reading(WeatherAlerts.Active(listOf(update)), evenLater)
        assertThat(followed.isListedBy(survivor, evenLater)).isTrue()
        assertThat(followed.updatedBy(survivor, evenLater).alert).isEqualTo(update)
    }

    @Test
    fun anUpdateWithNoEndLastsADayBesideOneWithAnEnd() {
        val hour = 3_600_000L
        val undated = storm.copy(id = "undated", replacesIds = listOf("storm-1"), endsAtEpochMillis = null)
        fun followedBeside(end: Long): String {
            val dated = undated.copy(id = "dated", endsAtEpochMillis = end)
            return warning.updatedBy(reading(WeatherAlerts.Active(listOf(undated, dated)), later), later).id
        }
        assertThat(followedBeside(later + 48 * hour)).isEqualTo("dated")
        assertThat(followedBeside(later + 23 * hour)).isEqualTo("undated")
    }

    @Test
    fun aLowerGradeUnderTheSameIdIsAnUpdateToo() {
        val lowered = storm.copy(severity = WeatherAlertSeverity.MODERATE)
        val listed = reading(WeatherAlerts.Active(listOf(lowered)), later)
        assertThat(warning.updatedBy(listed, later).severity).isEqualTo(WeatherAlertSeverity.MODERATE)
    }

    @Test
    fun anUnchangedIssueKeepsItsContentButTakesTheTimeOfEachSuccessfulCheck() {
        val sameAgain = storm.copy(detailsUrl = "https://forecast.weather.gov/2", replacesIds = listOf("storm-0"))
        val update = storm.copy(id = "storm-2", replacesIds = listOf("storm-1"))
        val away = GeoCoordinate(here.latitude + 0.01, here.longitude)
        assertThat(warning.updatedBy(reading(WeatherAlerts.Active(listOf(sameAgain)), later), later))
            .isEqualTo(warning.copy(origin = warning.origin.copy(checkedAtEpochMillis = later)))
        listOf(
            reading(WeatherAlerts.Active(listOf(update)), checkedAt - 1),
            reading(WeatherAlerts.Active(listOf(update)), later, away),
            reading(WeatherAlerts.Clear, later),
            reading(null, later)
        ).forEach { assertThat(warning.updatedBy(it, later)).isSameInstanceAs(warning) }
    }

    @Test
    fun aReadingWithNoSayInItShowsItAsCheckedWhereItCameFrom() {
        val unchecked = reading(null, later)
        val shown = warning.shownIn(unchecked, later)
        assertThat(shown.standingAlertsAt(later)).isEqualTo(WeatherAlerts.Active(listOf(storm)))
        assertThat(shown.alertOrigin).isEqualTo(warning.origin)

        val cleared = reading(WeatherAlerts.Clear, later)
        assertThat(warning.shownIn(cleared, later)).isEqualTo(cleared.snapshot)
    }
}
