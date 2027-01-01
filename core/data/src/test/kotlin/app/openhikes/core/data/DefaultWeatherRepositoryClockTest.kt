package app.openhikes.core.data

import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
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

    private fun setClockBack(by: Duration) = clock.set(clock.now().minus(by))

    private fun TestScope.pass(time: Duration) {
        clock.advanceBy(time)
        advanceTimeBy(time.toMillis())
        runCurrent()
    }
}
