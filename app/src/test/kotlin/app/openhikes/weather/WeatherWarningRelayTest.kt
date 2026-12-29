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
        alert = WeatherTestFixtures.severeAlert(
            "storm-1",
            endsAtEpochMillis = WeatherTestFixtures.DEFAULT_NOW_MILLIS + 3_600_000L
        ),
        origin = WeatherAlertOrigin(WeatherTestFixtures.THUMSEE_COORDINATE, WeatherTestFixtures.DEFAULT_NOW_MILLIS)
    )
    private val revision = storm.copy(
        alert = storm.alert.copy(id = "storm-2", replacesIds = listOf(storm.id)),
        origin = storm.origin.copy(checkedAtEpochMillis = storm.origin.checkedAtEpochMillis + 1)
    )
    private val repository = FakeWeatherRepository()

    @Test
    fun theRepositoryHearsOfATapAtOnceAndTheShellOnceTheWarningIsKnownToStand() = runTest {
        val answer = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { answer.await() }
        val relay = WeatherWarningRelay(repository, backgroundScope)

        relay.post(storm)
        assertThat(repository.openedWarnings).containsExactly(storm)
        assertThat(relay.pending.value?.request).isNull()

        answer.complete(storm)
        runCurrent()
        assertThat(relay.pending.value?.request?.warning).isEqualTo(storm)
        checkNotNull(relay.pending.value?.request).onShown()
        assertThat(relay.pending.value).isNull()
    }

    @Test
    fun eachRestoreResolvesTheOriginalTapEvenAfterSeveralRevisions() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        repository.openWarningAnswer = { revision }
        relay.post(storm)
        assertThat(relay.pending.value?.request?.warning).isEqualTo(revision)

        val extension = revision.copy(
            alert = revision.alert.copy(
                id = "storm-3",
                replacesIds = listOf(revision.id),
                endsAtEpochMillis = storm.origin.checkedAtEpochMillis + 10_800_000L
            )
        )
        repository.openWarningAnswer = { extension }
        val restarted = WeatherWarningRelay(repository, backgroundScope)
        restarted.restoreFrom(Bundle().also(relay::saveTo))
        assertThat(restarted.pending.value?.request?.warning).isEqualTo(extension)

        // Only the original notification ID is known to have been withdrawn.
        repository.openWarningAnswer = { if (it.id == storm.id) null else it }
        val next = WeatherWarningRelay(repository, backgroundScope)
        next.restoreFrom(Bundle().also(restarted::saveTo))
        assertThat(repository.openedWarnings).containsExactly(storm, storm, storm)
        assertThat(next.pending.value).isNull()
        assertThat(Bundle().also(next::saveTo).isEmpty).isTrue()
    }

    @Test
    fun rotationRechecksTheCurrentOriginalTapEvenWithAnOlderBundleAndARevisedAnswer() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        relay.post(storm.copy(placeName = "Earlier tap"))
        val saved = Bundle().also(relay::saveTo)
        repository.openWarningAnswer = { revision }
        relay.post(storm)
        val earlier = checkNotNull(relay.pending.value?.request)

        val extension = revision.copy(alert = revision.alert.copy(endsAtEpochMillis = revision.endEpochMillis + 1))
        repository.openWarningAnswer = { if (it == storm) extension else null }
        relay.restoreFrom(saved)
        assertThat(earlier.isCurrent()).isFalse()
        assertThat(relay.pending.value?.request?.isCurrent()).isTrue()
        earlier.onShown()
        assertThat(relay.pending.value?.request?.warning).isEqualTo(extension)

        repository.openWarningAnswer = { null }
        relay.restoreFrom(Bundle().also(relay::saveTo))
        assertThat(relay.pending.value).isNull()
        assertThat(Bundle().also(relay::saveTo).isEmpty).isTrue()
    }

    @Test
    fun aFreshActivityWaitsForRevalidationAndALateAnswerCannotReplaceANewerTap() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        relay.post(storm)
        val answer = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { answer.await() }
        relay.restoreFrom(null)
        assertThat(relay.pending.value?.request).isNull()

        repository.openWarningAnswer = { it }
        relay.post(revision)
        answer.complete(storm)
        runCurrent()
        assertThat(relay.pending.value?.request?.warning).isEqualTo(revision)
    }

    @Test
    fun rotationRejectsAnAnswerQueuedBeforeTheWarningEnded() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        val first = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { first.await() }
        relay.post(storm)
        val saved = Bundle().also(relay::saveTo)

        // The repository has answered, but the relay's continuation has not run yet.
        first.complete(revision)
        assertThat(relay.pending.value?.request).isNull()
        repository.openWarningAnswer = { null }
        relay.restoreFrom(saved)
        runCurrent()

        assertThat(relay.pending.value).isNull()
        assertThat(repository.openedWarnings).containsExactly(storm, storm)
        assertThat(Bundle().also(relay::saveTo).isEmpty).isTrue()
    }

    @Test
    fun aFreshActivityIgnoresAQueuedAnswerUntilTheOriginalTapIsRechecked() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        val first = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { first.await() }
        relay.post(storm)
        first.complete(storm)

        val recheck = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { recheck.await() }
        relay.restoreFrom(null)
        runCurrent()
        assertThat(relay.pending.value?.request).isNull()

        recheck.complete(revision)
        runCurrent()
        assertThat(relay.pending.value?.request?.warning).isEqualTo(revision)
        assertThat(repository.openedWarnings).containsExactly(storm, storm)
    }

    @Test
    fun restoringOlderSavedStateCannotDisplaceANewerTapWaitingForAnAnswer() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        relay.post(storm)
        val saved = Bundle().also(relay::saveTo)
        val answer = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { answer.await() }
        relay.post(revision)

        relay.restoreFrom(saved)
        assertThat(repository.openedWarnings).containsExactly(storm, revision, revision).inOrder()
        answer.complete(null)
        runCurrent()
        repository.openWarningAnswer = { it }
        relay.restoreFrom(saved)
        assertThat(repository.openedWarnings).hasSize(3)
        assertThat(relay.pending.value).isNull()
        assertThat(Bundle().also(relay::saveTo).isEmpty).isTrue()
    }

    @Test
    fun aLateAnswerCannotReviveAWithdrawnTapEvenWhenTheSameNotificationWasTappedTwice() = runTest {
        val first = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { first.await() }
        val relay = WeatherWarningRelay(repository, backgroundScope)
        relay.post(storm)
        repository.openWarningAnswer = { null }
        relay.post(storm)

        first.complete(revision)
        runCurrent()
        assertThat(relay.pending.value).isNull()
        assertThat(Bundle().also(relay::saveTo).isEmpty).isTrue()
    }

    @Test
    fun aLateWithdrawalCannotClearANewerTapOfTheSameNotification() = runTest {
        val first = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { first.await() }
        val relay = WeatherWarningRelay(repository, backgroundScope)
        relay.post(storm)
        repository.openWarningAnswer = { it }
        relay.post(storm)

        first.complete(null)
        runCurrent()
        assertThat(relay.pending.value?.request?.warning).isEqualTo(storm)
    }

    @Test
    fun showingAnEarlierRequestCannotConsumeANewTapWithTheSameDisplayedWarning() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        repository.openWarningAnswer = { revision }
        relay.post(storm)
        val earlier = checkNotNull(relay.pending.value?.request)
        val answer = CompletableDeferred<OpenedWeatherWarning?>()
        repository.openWarningAnswer = { answer.await() }
        relay.post(revision)
        assertThat(relay.pending.value?.request).isNull()
        earlier.onShown()
        assertThat(Bundle().also(relay::saveTo).isEmpty).isFalse()

        answer.complete(revision)
        runCurrent()
        val latest = checkNotNull(relay.pending.value?.request)
        assertThat(latest.warning).isEqualTo(earlier.warning)
        assertThat(latest).isNotEqualTo(earlier)
        earlier.onShown()
        assertThat(relay.pending.value?.request).isSameInstanceAs(latest)
        latest.onShown()
        assertThat(relay.pending.value).isNull()
        assertThat(Bundle().also(relay::saveTo).isEmpty).isTrue()
    }

    @Test
    fun aTapNotShownYetOutlivesTheProcessAndAShownOrEndedOneDoesNot() = runTest {
        val relay = WeatherWarningRelay(repository, backgroundScope)
        relay.post(storm)
        val saved = Bundle().also(relay::saveTo)

        val restarted = WeatherWarningRelay(repository, backgroundScope)
        restarted.restoreFrom(saved)
        runCurrent()
        assertThat(restarted.pending.value?.request?.warning).isEqualTo(storm)
        checkNotNull(restarted.pending.value?.request).onShown()
        restarted.restoreFrom(saved)
        restarted.restoreFrom(null)
        assertThat(repository.openedWarnings).containsExactly(storm, storm)
        assertThat(Bundle().also(restarted::saveTo).isEmpty).isTrue()

        repository.openWarningAnswer = { null }
        restarted.post(storm)
        runCurrent()
        assertThat(restarted.pending.value).isNull()
        assertThat(Bundle().also(restarted::saveTo).isEmpty).isTrue()
    }
}
