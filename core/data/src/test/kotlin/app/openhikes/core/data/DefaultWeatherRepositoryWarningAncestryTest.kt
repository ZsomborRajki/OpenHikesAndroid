package app.openhikes.core.data

import app.openhikes.core.common.weather.WeatherWarningCodec
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertPolicy
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class DefaultWeatherRepositoryWarningAncestryTest : WeatherWarningFixture() {
    private val north = part("north", "storm", 45)
    private val north2 = part("north2", north.id, 120)
    private val west = part("west", "storm", 180)

    @Test
    fun aLongerSiblingDoesNotHideTheExtensionOfTheOpenedWarning() = runTest {
        val repo = repository(backgroundScope)
        val tap = open(repo, north)
        checkAgain(repo, north2, west)
        val restarted = offlineRestart(repo)
        assertThat(restarted.openWarning(tap)?.alert).isEqualTo(north2)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(west)
        assertThat(store.storedWarning?.openedBranch).containsExactly(north2)
        clock.advanceBy(Duration.ofMinutes(60))
        assertThat(restarted.openWarning(tap)).isNull()
        assertThat(restarted.openWarning(intent(west))?.alert).isEqualTo(west)
    }

    @Test
    fun aFurtherSplitKeepsItsOwnExtremeAndSevereEndsApartFromTheOtherBranch() = runTest {
        val repo = repository(backgroundScope)
        val tap = open(repo, north.copy(severity = WeatherAlertSeverity.EXTREME))
        val peak = part("peak", north.id, 80).copy(severity = WeatherAlertSeverity.EXTREME)
        val gale = part("gale", "storm", 100).copy(severity = WeatherAlertSeverity.EXTREME)
        checkAgain(repo, peak, north2, gale, west)
        val tail = part("tail", north2.id, 140)
        checkAgain(repo, gale, tail, west, peak)

        val restarted = offlineRestart(repo)
        assertThat(restarted.openWarning(tap)?.alert).isEqualTo(peak)
        assertThat(store.storedWarning?.openedBranch).containsExactly(peak, tail)
        clock.advanceBy(Duration.ofMinutes(25))
        assertThat(restarted.openWarning(tap)?.alert).isEqualTo(tail)
        assertThat(restarted.openWarning(intent(peak))).isNull()
        clock.advanceBy(Duration.ofMinutes(20))
        assertThat(restarted.openWarning(tap)?.alert).isEqualTo(tail)
        assertThat(restarted.openWarning(intent(gale))).isNull()
        runCurrent()
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(west)
    }

    @Test
    fun withdrawingTheDescendantLeavesOnlyItsSibling() = runTest {
        val repo = repository(backgroundScope)
        val tap = open(repo, north.copy(endsAtEpochMillis = north2.endsAtEpochMillis))
        checkAgain(repo, north2, west)
        checkAgain(repo, west)
        val restarted = offlineRestart(repo)
        assertThat(restarted.openWarning(tap)).isNull()
        assertThat(restarted.openWarning(intent(west))?.alert).isEqualTo(west)
    }

    @Test
    fun trimmingLongChainsPreservesTheOpenedBranchAndNoDanglingLinks() = runTest {
        val repo = repository(backgroundScope)
        val tap = open(repo, north)
        val sibling = part("sibling", "storm", 360)
        var latest = north
        val limit = WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT
        repeat(limit + 2) { index ->
            latest = part("issue-$index", latest.id, 180)
            checkAgain(repo, latest, sibling)
        }

        val restarted = offlineRestart(repo)
        assertThat(restarted.openWarning(tap)?.alert).isEqualTo(latest)
        val saved = checkNotNull(store.storedWarning)
        val ids = saved.history.map { it.id }
        assertThat(ids).hasSize(limit)
        assertThat(ids.first()).isEqualTo(north.id)
        assertThat(ids).containsAtLeast(sibling.id, latest.id)
        val links = checkNotNull(saved.parents)
        assertThat(ids).containsAtLeastElementsIn(links.keys + links.values.flatten())
    }

    @Test
    fun anUpgradeOfTheOpenedBranchStillInterruptsWithItsLongerSiblingStanding() = runTest {
        val repo = repository(backgroundScope)
        val tap = open(repo, north)
        checkAgain(repo, north2, west)
        val upgrade = north2.copy(severity = WeatherAlertSeverity.EXTREME)
        checkAgain(repo, upgrade, west)
        repo.openWarning(tap)
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(north, upgrade).inOrder()
    }

    @Test
    fun anOlderStandingDescendantCanStillBeReplacedAfterManyAdvisories() = runTest {
        val repo = repository(backgroundScope)
        val tap = open(repo, north)
        val descendant = part("descendant", north.id, 240)
        val sibling = part("sibling", "storm", 360)
        checkAgain(repo, descendant, sibling)
        repeat(WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT) { index ->
            checkAgain(repo, descendant, sibling, advisory("advisory-$index", replacing = sibling.id))
        }
        val tail = part("tail", descendant.id, 180)
        checkAgain(repo, tail, sibling)

        val restarted = offlineRestart(repo)
        assertThat(restarted.openWarning(tap)?.alert).isEqualTo(tail)
        assertThat(restarted.openWarning(intent(sibling))?.alert).isEqualTo(sibling)
    }

    @Test
    fun aDelayedIntentKeepsTheOriginalIdWhenTheNotificationWasAlreadyUpdated() = runTest {
        val repo = repository(backgroundScope)
        warnOf(north)
        walkUnder(repo)
        val tap = intent(north)
        val update = north2.copy(replacesIds = listOf(north.id, "storm"))
        checkAgain(repo, update)
        assertThat(repo.openWarning(tap)?.alert).isEqualTo(update)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(repo, update)
        assertThat(store.storedWarning?.openedBranch).isEmpty()
        val tail = part("tail", update.id, 120)
        checkAgain(repo, tail, west)
        assertThat(offlineRestart(repo).openWarning(tap)?.alert).isEqualTo(tail)
    }

    private fun part(id: String, parent: String, minutes: Long) = tapped.alert.copy(
        id = id,
        replacesIds = listOf(parent),
        endsAtEpochMillis = millisIn(Duration.ofMinutes(minutes))
    )

    private fun intent(alert: WeatherAlertSummary): OpenedWeatherWarning =
        checkNotNull(WeatherWarningCodec.decode(WeatherWarningCodec.encode(tapped.copy(alert = alert))))

    private suspend fun TestScope.open(
        repo: DefaultWeatherRepository,
        alert: WeatherAlertSummary
    ): OpenedWeatherWarning {
        warnOf(alert)
        walkUnder(repo)
        val tap = intent(checkNotNull(notifier.showing).alert)
        repo.openWarning(tap)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        return tap
    }

    private fun TestScope.offlineRestart(repo: DefaultWeatherRepository): DefaultWeatherRepository {
        warnings.answer(WeatherAlerts.Clear)
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(store.stored?.subject?.coordinate).isEqualTo(budapest)
        store.storedWarning = WeatherWarningCodec.decodePosted(
            WeatherWarningCodec.encodePosted(checkNotNull(store.storedWarning))
        )
        forecast.failWith()
        clock.advanceBy(Duration.ofMinutes(58))
        return repository(backgroundScope)
    }
}
