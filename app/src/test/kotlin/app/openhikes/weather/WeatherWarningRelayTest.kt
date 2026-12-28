package app.openhikes.weather

import android.app.Application
import android.os.Bundle
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeWeatherRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WeatherWarningRelayTest {
    private val storm = OpenedWeatherWarning(
        alert = WeatherTestFixtures.severeAlert("storm-1"),
        origin = WeatherAlertOrigin(WeatherTestFixtures.THUMSEE_COORDINATE, WeatherTestFixtures.DEFAULT_NOW_MILLIS)
    )
    private val repository = FakeWeatherRepository()

    @Test
    fun theRepositoryHearsOfATapAtOnceAndTheShellOnceTheWarningIsKnownToStand() = runTest {
        val answer = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { answer.await() }
        val relay = WeatherWarningRelay(repository, backgroundScope)

        relay.post(storm)
        assertThat(repository.openedWarnings).containsExactly(storm)
        assertThat(relay.pending.value).isNull()

        answer.complete(storm)
        runCurrent()
        assertThat(relay.pending.value).isEqualTo(storm)
        relay.consume(storm)
        assertThat(relay.pending.value).isNull()
    }

    @Test
    fun aRestoredTapHandsTheRevisionToTheShellAndSavesItUntilShown() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        relay.post(storm)
        val saved = Bundle().also(relay::saveTo)
        val revision = storm.copy(
            alert = storm.alert.copy(id = "storm-2", replacesIds = listOf(storm.id)),
            origin = storm.origin.copy(checkedAtEpochMillis = storm.origin.checkedAtEpochMillis + 1)
        )
        repository.openWarningAnswer = { revision }
        val restarted = WeatherWarningRelay(repository, backgroundScope)
        restarted.restoreFrom(saved)
        runCurrent()

        assertThat(restarted.pending.value).isEqualTo(revision)
        val next = WeatherWarningRelay(repository, backgroundScope)
        next.restoreFrom(Bundle().also(restarted::saveTo))
        // The bounded saved-state codec omits the chain of earlier issues.
        assertThat(repository.openedWarnings.last())
            .isEqualTo(revision.copy(alert = revision.alert.copy(replacesIds = emptyList())))
        restarted.consume(revision)
        assertThat(Bundle().also(restarted::saveTo).isEmpty).isTrue()
    }

    @Test
    fun aTapNotShownYetOutlivesTheProcessAndAShownOrEndedOneDoesNot() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        relay.post(storm)
        val saved = Bundle().also(relay::saveTo)

        val restarted = WeatherWarningRelay(repository, backgroundScope)
        restarted.restoreFrom(saved)
        runCurrent()
        assertThat(restarted.pending.value).isEqualTo(storm)
        restarted.consume(storm)
        assertThat(Bundle().also(restarted::saveTo).isEmpty).isTrue()

        repository.openWarningAnswer = { null }
        restarted.post(storm)
        runCurrent()
        assertThat(restarted.pending.value).isNull()
        assertThat(Bundle().also(restarted::saveTo).isEmpty).isTrue()
    }
}
