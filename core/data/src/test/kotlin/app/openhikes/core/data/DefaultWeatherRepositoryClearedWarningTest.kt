package app.openhikes.core.data

import app.openhikes.core.common.weather.WeatherWarningCodec
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherRequestState
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class DefaultWeatherRepositoryClearedWarningTest : WeatherWarningFixture() {
    private val north = tapped.alert.copy(
        id = "north",
        replacesIds = listOf("storm"),
        endsAtEpochMillis = millisIn(Duration.ofMinutes(180))
    )
    private val shortened = north.copy(
        id = "north2",
        replacesIds = listOf(north.id),
        endsAtEpochMillis = millisIn(Duration.ofMinutes(60))
    )
    private val west = north.copy(id = "west", endsAtEpochMillis = millisIn(Duration.ofMinutes(120)))

    @Test
    fun restoringATapAfterStartupClearedBothBranchesCannotRestoreTheOriginalEnd() = runTest {
        val repo = repository(backgroundScope)
        val tap = openNorth(repo)
        checkAgain(repo, shortened, west)
        moveAway(repo)
        assertThat(store.storedWarning?.openedBranch).containsExactly(shortened)
        store.storedWarning = WeatherWarningCodec.decodePosted(
            WeatherWarningCodec.encodePosted(checkNotNull(store.storedWarning))
        )
        clock.advanceBy(Duration.ofMinutes(128))
        forecast.failWith()
        val restarted = repository(backgroundScope)
        restarted.start()
        runCurrent()
        assertThat(store.storedWarning).isNull()
        assertThat(restarted.openWarning(tap)).isNull()
        runCurrent()
        assertThat(store.storedWarning).isNull()
        assertThat(restarted.openWarning(tapped)).isEqualTo(tapped)
    }

    @Test
    fun theTapItselfCanBeTheFirstToFindTheShortenedWarningOver() = runTest {
        val repo = repository(backgroundScope)
        val tap = openNorth(repo)
        checkAgain(repo, shortened)
        moveAway(repo)
        clock.advanceBy(Duration.ofMinutes(58))
        assertThat(repo.openWarning(tap)).isNull()
        runCurrent()
        assertThat(store.storedWarning).isNull()
        assertThat(repo.openWarning(tap)).isNull()
        val fresh = tap.copy(origin = tap.origin.copy(checkedAtEpochMillis = clock.nowEpochMillis()))
        assertThat(repo.openWarning(fresh)).isEqualTo(fresh)
    }

    @Test
    fun replayAfterTheDowngradeLeavesTheNextSevereNotificationEligible() = runTest {
        val repo = repository(backgroundScope)
        val tap = openNorth(repo)
        checkAgain(repo, north.copy(severity = WeatherAlertSeverity.MODERATE))
        assertThat(store.storedWarning).isNull()
        moveAway(repo)
        assertThat(repo.openWarning(tap)).isNull()
        warnOf(north)
        walkUnder(repo)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(north, north)
        assertThat(repo.openWarning(checkNotNull(notifier.showing))?.alert).isEqualTo(north)
    }

    private suspend fun TestScope.openNorth(repo: DefaultWeatherRepository): OpenedWeatherWarning {
        warnOf(north)
        walkUnder(repo)
        val tap = checkNotNull(WeatherWarningCodec.decode(WeatherWarningCodec.encode(checkNotNull(notifier.showing))))
        assertThat(repo.openWarning(tap)?.alert).isEqualTo(north)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        return tap
    }

    private fun TestScope.moveAway(repo: DefaultWeatherRepository) {
        warnings.answer(WeatherAlerts.Clear)
        // Evict even the in-process reading that witnessed the revision.
        repeat(WeatherRequestState.TRACKED_SUBJECT_LIMIT) { index ->
            repo.focusOnPlace(budapest.copy(latitude = budapest.latitude + index), "Place $index")
            runCurrent()
        }
        assertThat(store.stored?.subject?.coordinate).isNotEqualTo(trailhead)
    }
}
