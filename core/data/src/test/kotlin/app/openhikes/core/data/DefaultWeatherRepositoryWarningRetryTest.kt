package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** A warning check that fails while its forecast arrives is asked again soon, for the warnings alone. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DefaultWeatherRepositoryWarningRetryTest : WeatherWarningFixture() {
    private val storm = WeatherTestFixtures.severeAlert("storm-1")

    @Test
    fun aWarningMissedByAFailedCheckIsAnnouncedOnceByTheFirstRetry() = runTest {
        val repo = repository(backgroundScope)
        warnings.failWith()
        walkUnder(repo)
        assertThat(notifier.postedAlerts).isEmpty()

        warnOf(storm)
        pass(Duration.ofSeconds(4))
        assertThat(warnings.requestedCoordinates).hasSize(1)
        pass(Duration.ofSeconds(1))
        assertThat(warnings.requestedCoordinates).containsExactly(trailhead, trailhead)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(storm)
        assertThat(repo.badgeState.value.snapshot?.alertOrigin)
            .isEqualTo(WeatherAlertOrigin(trailhead, clock.nowEpochMillis()))

        // Answered: nothing more goes out until the forecast is due, and it rings no more.
        pass(Duration.ofMinutes(14))
        assertThat(warnings.requestedCoordinates).hasSize(2)
        assertThat(forecast.requestedCoordinates).hasSize(1)
        pass(Duration.ofMinutes(1))
        assertThat(forecast.requestedCoordinates).hasSize(2)
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    @Test
    fun retriesFollowTheLadderOfAFailedForecastWithoutAskingForAnother() = runTest {
        val repo = repository(backgroundScope)
        warnings.failWith()
        walkUnder(repo)

        for ((index, seconds) in listOf(5L, 30L, 120L).withIndex()) {
            pass(Duration.ofSeconds(seconds - 1))
            assertThat(warnings.requestedCoordinates).hasSize(index + 1)
            pass(Duration.ofSeconds(1))
            assertThat(warnings.requestedCoordinates).hasSize(index + 2)
        }
        assertThat(forecast.requestedCoordinates).hasSize(1)

        // The next forecast is due before the fourth retry, and brings its own check.
        pass(Duration.ofSeconds(900 - 155 - 1))
        assertThat(warnings.requestedCoordinates).hasSize(4)
        pass(Duration.ofSeconds(1))
        assertThat(forecast.requestedCoordinates).hasSize(2)
        assertThat(warnings.requestedCoordinates).hasSize(5)
        pass(Duration.ofSeconds(899))
        assertThat(warnings.requestedCoordinates).hasSize(5)
    }

    @Test
    fun aCheckThatFailsAfterTheForecastWasShownIsRetriedToo() = runTest {
        val slowAnswer = CompletableDeferred<WeatherAlerts>()
        warnings.provider = { slowAnswer.await() }
        val repo = repository(backgroundScope)
        walkUnder(repo)
        pass(Duration.ofSeconds(20))
        assertThat(warnings.requestedCoordinates).hasSize(1)

        slowAnswer.completeExceptionally(IllegalStateException("no answer"))
        runCurrent()
        warnOf(storm)
        pass(Duration.ofSeconds(5))
        assertThat(warnings.requestedCoordinates).hasSize(2)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(storm)
    }

    @Test
    fun aPlaceNoAuthorityWatchesIsNotAskedAboutAgain() = runTest {
        warnings.answer(WeatherAlerts.Unavailable)
        walkUnder(repository(backgroundScope))

        pass(Duration.ofMinutes(14))
        assertThat(warnings.requestedCoordinates).hasSize(1)
    }

    @Test
    fun aWarningStillStandingStaysShownWhileItsCheckIsRetried() = runTest {
        val repo = repository(backgroundScope)
        warnOf(storm)
        walkUnder(repo)
        val checked = repo.badgeState.value.snapshot?.alertOrigin

        warnings.failWith()
        pass(Duration.ofMinutes(15))
        pass(Duration.ofSeconds(5))
        assertThat(warnings.requestedCoordinates).hasSize(3)
        assertThat(repo.badgeState.value.snapshot?.alerts).isEqualTo(WeatherAlerts.Active(listOf(storm)))
        assertThat(repo.badgeState.value.snapshot?.alertOrigin).isEqualTo(checked)
        assertThat(notifier.showing?.alert).isEqualTo(storm)
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    @Test
    fun aPlaceSheetThatCarriesAnOlderWarningOverAFailedCheckOwesTheRetryAsWell() = runTest {
        val repo = repository(backgroundScope)
        warnOf(storm)
        val place = WeatherSubject.Place(budapest, "Budapest")
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()

        warnings.failWith()
        repo.placeForecast(place).toList()
        runCurrent()
        assertThat(repo.badgeState.value.snapshot?.alerts).isEqualTo(WeatherAlerts.Active(listOf(storm)))
        assertThat(warnings.requestedCoordinates).hasSize(2)

        warnings.answer(WeatherAlerts.Clear)
        pass(Duration.ofSeconds(5))
        assertThat(repo.badgeState.value.snapshot?.alerts).isEqualTo(WeatherAlerts.Clear)
    }

    @Test
    fun aForecastAskedForMeanwhileTakesThePlaceOfARetryStillOut() = runTest {
        val repo = repository(backgroundScope)
        warnings.failWith()
        walkUnder(repo)
        var underWay = 0
        var mostUnderWay = 0
        warnings.provider = {
            underWay += 1
            mostUnderWay = maxOf(mostUnderWay, underWay)
            try {
                CompletableDeferred<WeatherAlerts>().await()
            } finally {
                underWay -= 1
            }
        }
        pass(Duration.ofSeconds(5))
        pass(Duration.ofSeconds(60))
        assertThat(warnings.requestedCoordinates).hasSize(2)

        repo.refreshNow()
        runCurrent()

        assertThat(warnings.requestedCoordinates).hasSize(3)
        assertThat(mostUnderWay).isEqualTo(1)
    }

    @Test
    fun aHikeWhosePositionStaysOnThePhoneHoldsTheRetryBack() = runTest {
        val repo = repository(backgroundScope)
        var mayAskNow = true
        repo.checkWith(object : HikeWeatherCheck {
            override val mayAsk get() = mayAskNow
            override val session = WeatherAlertSession.Walking(walkedHike)
        })
        warnings.failWith()
        walkUnder(repo)

        mayAskNow = false
        warnOf(storm)
        pass(Duration.ofMinutes(1))
        assertThat(warnings.requestedCoordinates).hasSize(1)

        mayAskNow = true
        repo.resumeRequests()
        runCurrent()
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(storm)
        assertThat(forecast.requestedCoordinates).hasSize(1)
    }

    @Test
    fun aHikerWhoMovedOnIsAskedAboutWhereTheyAreNotWhereTheCheckFailed() = runTest {
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Recording)
        warnings.failWith()
        repo.pinToHiker(trailhead)
        runCurrent()
        val farther = GeoCoordinate(trailhead.latitude + 0.05, trailhead.longitude)
        repo.hikerMoved(farther)
        runCurrent()

        warnOf(storm)
        pass(Duration.ofSeconds(59))
        assertThat(warnings.requestedCoordinates).containsExactly(trailhead)
        pass(Duration.ofSeconds(1))
        assertThat(warnings.requestedCoordinates).containsExactly(trailhead, farther).inOrder()
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(storm)
    }

    private fun TestScope.pass(time: Duration) {
        clock.advanceBy(time)
        advanceTimeBy(time.toMillis())
        runCurrent()
    }
}
