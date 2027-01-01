package app.openhikes.core.data

import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Forecasts and severe-weather warnings on a phone whose own clock is wrong, or is put right. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DefaultWeatherRepositoryClockTest : WeatherWarningFixture() {
    private val storm = WeatherTestFixtures.severeAlert("storm-1")

    @Test
    fun aClockSetBackHoldsUpNeitherRefreshNorTheNextWarningCheck() = runTest {
        val repo = repository(backgroundScope)
        walkUnder(repo)
        setClockBack(Duration.ofHours(2))

        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
        assertThat(warnings.requestedCoordinates).hasSize(2)

        warnOf(storm)
        pass(Duration.ofMinutes(15))
        assertThat(warnings.requestedCoordinates).hasSize(3)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(storm)
    }

    @Test
    fun aClockSetBackDoesNotHoldUpTheRetryOfAFailedForecast() = runTest {
        val answering = forecast.provider
        forecast.failWith()
        val repo = repository(backgroundScope)
        walkUnder(repo)
        setClockBack(Duration.ofHours(2))

        forecast.provider = answering
        warnOf(storm)
        pass(Duration.ofSeconds(5))

        assertThat(forecast.requestedCoordinates).hasSize(2)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(storm)
    }

    @Test
    fun aClockAQuarterHourFastStillAnnouncesAWarning() = runTest {
        assertAnnouncedWithClockFastBy(Duration.ofMinutes(17))
    }

    @Test
    fun aClockAnHourFastStillAnnouncesAWarningThatSeemsOver() = runTest {
        assertAnnouncedWithClockFastBy(Duration.ofMinutes(60))
    }

    @Test
    fun aWarningStillEndsOnTimeByARightClock() = runTest {
        answerByTheProvidersClock(trueNow = { clock.now() })
        warnOf(storm.copy(endsAtEpochMillis = millisIn(Duration.ofMinutes(10))))
        val repo = repository(backgroundScope)
        walkUnder(repo)

        val reading = checkNotNull(repo.badgeState.value.snapshot)
        assertThat(reading.standingAlertsAt(millisIn(Duration.ofMinutes(9)))).isEqualTo(reading.alerts)
        assertThat(reading.standingAlertsAt(millisIn(Duration.ofMinutes(10)))).isNull()
    }

    @Test
    fun withoutASignalAWarningOnAFastClockStandsUntilItsEndAndNoLongerThanTheQuarterHour() = runTest {
        val trueNow = Instant.parse("2026-06-15T10:14:00Z")
        answerByTheProvidersClock { trueNow }
        clock.set(trueNow.plus(Duration.ofDays(1)))
        warnOf(storm.copy(endsAtEpochMillis = trueNow.plus(Duration.ofHours(5)).toEpochMilli()))
        val repo = repository(backgroundScope)
        walkUnder(repo)
        val reading = checkNotNull(repo.badgeState.value.snapshot)
        val posted = notifier.postedAlerts.single().first

        assertThat(reading.standingAlertsAt(millisIn(Duration.ofMinutes(299))))
            .isEqualTo(WeatherAlerts.Active(listOf(posted)))
        assertThat(reading.standingAlertsAt(millisIn(Duration.ofMinutes(315)))).isNull()
        assertThat(notifier.showing?.standsAt(millisIn(Duration.ofMinutes(299)))).isTrue()
        assertThat(notifier.showing?.standsAt(millisIn(Duration.ofMinutes(315)))).isFalse()
    }

    @Test
    fun aCheckAfterTheClockIsPutRightStillUpdatesAndWithdrawsTheNotification() = runTest {
        setClockBack(Duration.ofHours(-1))
        warnOf(storm)
        val repo = repository(backgroundScope)
        walkUnder(repo)
        val tap = checkNotNull(notifier.showing)
        setClockBack(Duration.ofHours(1))

        val update = storm.copy(id = "storm-2", replacesIds = listOf(storm.id))
        checkAgain(repo, update)
        assertThat(notifier.showing?.alert).isEqualTo(update)
        assertThat(repo.openWarning(tap)?.alert).isEqualTo(update)

        warnings.answer(WeatherAlerts.Clear)
        pass(Duration.ofMinutes(15))
        assertThat(notifier.showing).isNull()
        assertThat(repo.openWarning(tap)).isNull()
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    /** The true time is 14 minutes past a quarter hour, and the warning stands for half an hour more. */
    private fun TestScope.assertAnnouncedWithClockFastBy(ahead: Duration) {
        val trueNow = Instant.parse("2026-06-15T10:14:00Z")
        answerByTheProvidersClock { trueNow }
        clock.set(trueNow.plus(ahead))
        val standing = storm.copy(endsAtEpochMillis = trueNow.plus(Duration.ofMinutes(30)).toEpochMilli())
        warnOf(standing)
        val repo = repository(backgroundScope)
        walkUnder(repo)

        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(standing)
        val reading = checkNotNull(repo.badgeState.value.snapshot)
        val now = clock.nowEpochMillis()
        assertThat(reading.standingAlertsAt(now)).isEqualTo(WeatherAlerts.Active(listOf(standing)))
        assertThat(reading.isStale(now)).isFalse()
        assertThat(reading.capturedAtEpochMillis).isEqualTo(Instant.parse("2026-06-15T10:00:00Z").toEpochMilli())
    }

    /** As Open-Meteo does, which rounds its own time down to the quarter hour. */
    private fun answerByTheProvidersClock(trueNow: () -> Instant) {
        forecast.provider = {
            val quarter = Duration.ofMinutes(15).toMillis()
            WeatherTestFixtures.snapshot(nowEpochMillis = trueNow().toEpochMilli() / quarter * quarter, alerts = null)
        }
    }

    private fun setClockBack(by: Duration) = clock.set(clock.now().minus(by))

    private fun TestScope.pass(time: Duration) {
        clock.advanceBy(time)
        advanceTimeBy(time.toMillis())
        runCurrent()
    }
}
