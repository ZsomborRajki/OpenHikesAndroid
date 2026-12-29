package app.openhikes.core.data

import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlerts
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class DefaultWeatherRepositoryWarningDowngradeTest : WeatherWarningFixture() {
    private val severe = tapped.alert.copy(endsAtEpochMillis = millisIn(Duration.ofHours(1)))
    private val extreme = severe.copy(severity = WeatherAlertSeverity.EXTREME)

    @Test
    fun aReturnToExtremeAfterRestartInterruptsAgain() = runTest {
        val repo = openExtreme()
        checkAgain(repo, severe)
        switchPlace(repo)

        warnOf(extreme)
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(extreme, extreme)
    }

    @Test
    fun aSevereExtensionStaysQuietAfterTheOriginalExtremeWarningEnds() = runTest {
        val repo = openExtreme()
        checkAgain(repo, severe)
        val extended = severe.copy(
            id = "extended",
            replacesIds = listOf(severe.id),
            endsAtEpochMillis = millisIn(Duration.ofHours(3))
        )
        checkAgain(repo, extended)
        switchPlace(repo)
        clock.advanceBy(Duration.ofHours(2))

        warnOf(extended)
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(extreme)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(extended)
        assertThat(store.storedWarning?.isRead).isTrue()
    }

    @Test
    fun aDelayedTapDoesNotSilenceAnUpgradeOrItsRetryOnTheOriginalWalk() = runTest {
        val repo = openExtreme()
        val tap = tapped.copy(alert = extreme)
        checkAgain(repo, severe)
        assertThat(repo.openWarning(tap)?.alert).isEqualTo(severe)
        walkUnder(repo)

        notifier.shouldSucceed = false
        checkAgain(repo, extreme)
        assertThat(notifier.postedAlerts).hasSize(2)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(severe)
        assertThat(store.storedWarning?.isRead).isTrue()

        notifier.shouldSucceed = true
        checkAgain(repo, extreme)
        checkAgain(repo, extreme)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(extreme, extreme, extreme)
        assertThat(store.storedWarning?.isRead).isFalse()
    }

    @Test
    fun aSplitKeepsTheWorstStandingPartThenItsLongestSevereSiblingInObservationOrder() = runTest {
        val repo = openExtreme()
        val north = severe.copy(id = "north", replacesIds = listOf(extreme.id))
        val south = north.copy(id = "south", endsAtEpochMillis = millisIn(Duration.ofHours(3)))
        val west = north.copy(id = "west", severity = WeatherAlertSeverity.EXTREME)
        checkAgain(repo, north, south, west)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(west)

        checkAgain(repo, south, north)
        val kept = checkNotNull(store.storedWarning)
        assertThat(kept.warning.alert).isEqualTo(south)
        assertThat(kept.history.map { it.id }).containsExactly(extreme.id, north.id, south.id, west.id).inOrder()
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    private suspend fun TestScope.openExtreme(): DefaultWeatherRepository {
        val repo = repository(backgroundScope)
        warnOf(extreme)
        walkUnder(repo)
        repo.openWarning(checkNotNull(notifier.showing))
        notifier.showing = null
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        return repo
    }

    private fun TestScope.switchPlace(repo: DefaultWeatherRepository) {
        warnings.answer(WeatherAlerts.Clear)
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(store.stored?.subject?.coordinate).isEqualTo(budapest)
    }
}
