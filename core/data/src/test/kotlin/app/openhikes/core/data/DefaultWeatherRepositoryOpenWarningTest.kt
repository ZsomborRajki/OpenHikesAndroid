package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What a tap on a severe-weather notification finds: whether the warning still stands, whatever the
 * app has looked at or lost since, and that it is not announced again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DefaultWeatherRepositoryOpenWarningTest : WeatherWarningFixture() {
    /** A notifier still reading the hiker's settings until [go] completes. */
    private inner class SlowNotifier(val go: CompletableDeferred<Unit> = CompletableDeferred()) : WeatherAlertNotifier {
        override suspend fun notifySevereAlert(
            warning: OpenedWeatherWarning,
            postIfCurrent: suspend (post: () -> Boolean) -> Boolean
        ): Boolean {
            go.await()
            return notifier.notifySevereAlert(warning, postIfCurrent)
        }
    }

    @Test
    fun aStandingWarningIsConfirmedWhereverTheBadgeIsWithoutARequest() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        assertThat(notifier.showing).isEqualTo(tapped)
        // Another place's all-clear says nothing about the trail, nor does a recording elsewhere.
        warnings.answer(WeatherAlerts.Clear)
        clock.advanceBy(Duration.ofMinutes(5))
        repo.focusOnPlace(budapest, "Budapest")
        repo.pinToHiker(budapest)
        runCurrent()

        assertThat(repo.openWarning(tapped)).isNotNull()

        assertThat(repo.badgeState.value.subject).isEqualTo(WeatherSubject.Me(budapest))
        assertThat(forecast.requestedCoordinates).containsExactly(trailhead, budapest, budapest).inOrder()
        assertThat(notifier.showing).isNotNull()
    }

    @Test
    fun aStandingWarningIsConfirmedOfflineAfterTheProcessEndedOnAnotherPlace() = runTest {
        val first = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(first)
        warnings.answer(WeatherAlerts.Clear)
        first.focusOnPlace(budapest, "Budapest")
        runCurrent()
        forecast.failWith()

        assertThat(repository(backgroundScope).openWarning(tapped)).isNotNull()
    }

    @Test
    fun aWarningANewerCheckThereNoLongerListsIsOverWhateverTheCheckWasFor() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        warnings.answer(WeatherAlerts.Clear)
        clock.advanceBy(Duration.ofMinutes(5))
        repo.focusOnPlace(trailhead, "Dropped Pin")
        runCurrent()

        assertThat(repo.openWarning(tapped)).isNull()
        assertThat(notifier.showing).isNull()
    }

    @Test
    fun aLaterProcessTakesDownTheNotificationOfAWarningWithdrawnSince() = runTest {
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repository(backgroundScope))
        clock.advanceBy(Duration.ofMinutes(20))

        val restarted = repository(backgroundScope)
        warnings.answer(WeatherAlerts.Clear)
        restarted.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(notifier.showing).isEqualTo(tapped)

        restarted.focusOnPlace(trailhead, "Dropped Pin")
        runCurrent()
        assertThat(notifier.showing).isNull()
        assertThat(store.storedWarning).isNull()
    }

    @Test
    fun aLaterProcessTakesDownTheNotificationOfAWarningThatHasEndedAndNoneBefore() = runTest {
        warnOf(WeatherTestFixtures.severeAlert("storm-1", endsAtEpochMillis = millisIn(Duration.ofHours(1))))
        walkUnder(repository(backgroundScope))
        clock.advanceBy(Duration.ofMinutes(59))
        repository(backgroundScope).start()
        runCurrent()
        assertThat(notifier.showing?.id).isEqualTo("storm-1")

        clock.advanceBy(Duration.ofMinutes(1))
        repository(backgroundScope).start()
        runCurrent()

        assertThat(notifier.showing).isNull()
        assertThat(store.storedWarning).isNull()
    }

    @Test
    fun aCheckOfAnotherPlaceTakesDownTheNotificationOfAWarningThatHasEnded() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1", endsAtEpochMillis = millisIn(Duration.ofHours(1))))
        walkUnder(repo)
        clock.advanceBy(Duration.ofHours(1))

        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()

        assertThat(notifier.showing).isNull()
        assertThat(store.storedWarning).isNull()
    }

    @Test
    fun theNotificationOfAnExtendedWarningStaysUntilItsNewEndWithoutAnotherAlert() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1", endsAtEpochMillis = millisIn(Duration.ofHours(1))))
        walkUnder(repo)
        val newEnd = millisIn(Duration.ofHours(3))
        checkAgain(
            repo,
            WeatherTestFixtures.severeAlert(
                id = "storm-2",
                endsAtEpochMillis = millisIn(Duration.ofHours(2)),
                replacesIds = listOf("storm-1")
            )
        )
        // The authority names only the issue before, not the one that was announced.
        checkAgain(
            repo,
            WeatherTestFixtures.severeAlert("storm-3", endsAtEpochMillis = newEnd, replacesIds = listOf("storm-2"))
        )
        assertThat(notifier.showing?.id).isEqualTo("storm-3")
        assertThat(notifier.showing?.endEpochMillis).isEqualTo(newEnd)
        assertThat(notifier.showing?.placeName).isEqualTo("Flatirons")
        assertThat(notifier.postedAlerts).hasSize(1)

        clock.advanceBy(Duration.ofHours(2))
        repository(backgroundScope).start()
        runCurrent()
        assertThat(notifier.showing?.id).isEqualTo("storm-3")

        clock.advanceBy(Duration.ofHours(1))
        repository(backgroundScope).start()
        runCurrent()
        assertThat(notifier.showing).isNull()
    }

    @Test
    fun theNotificationOfAShortenedWarningGoesByItsNewEnd() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1", endsAtEpochMillis = millisIn(Duration.ofHours(3))))
        walkUnder(repo)
        val newEnd = millisIn(Duration.ofHours(1))
        checkAgain(
            repo,
            WeatherTestFixtures.severeAlert("storm-2", endsAtEpochMillis = newEnd, replacesIds = listOf("storm-1"))
        )
        assertThat(notifier.showing?.endEpochMillis).isEqualTo(newEnd)
        assertThat(notifier.postedAlerts).hasSize(1)

        clock.advanceBy(Duration.ofHours(1))
        repository(backgroundScope).start()
        runCurrent()
        assertThat(notifier.showing).isNull()
    }

    @Test
    fun anUpdateCheckedNearbyLeavesTheNotificationAtThePlaceItNames() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        warnOf(WeatherTestFixtures.severeAlert("storm-2", replacesIds = listOf("storm-1")))
        clock.advanceBy(Duration.ofMinutes(5))
        repo.focusOnPlace(trailhead.copy(latitude = trailhead.latitude + 0.0027), "300 m north")
        runCurrent()
        assertThat(notifier.showing?.id).isEqualTo("storm-2")
        assertThat(notifier.showing?.origin)
            .isEqualTo(WeatherAlertOrigin(trailhead, checkedAtEpochMillis = clock.nowEpochMillis()))

        // Within reach of the check that found the update, but not of the place named.
        warnings.answer(WeatherAlerts.Clear)
        clock.advanceBy(Duration.ofMinutes(5))
        repo.focusOnPlace(trailhead.copy(latitude = trailhead.latitude + 0.0054), "600 m north")
        runCurrent()
        assertThat(notifier.showing?.id).isEqualTo("storm-2")
    }

    @Test
    fun aWarningReplacedByTwoKeepsItsNotificationWhileEitherStands() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        val north = WeatherTestFixtures.severeAlert(
            id = "north",
            endsAtEpochMillis = millisIn(Duration.ofHours(1)),
            replacesIds = listOf("storm-1")
        )
        val south = north.copy(id = "south", endsAtEpochMillis = millisIn(Duration.ofHours(2)))
        checkAgain(repo, north, south)
        assertThat(notifier.showing?.id).isEqualTo("south")

        checkAgain(repo, north)
        assertThat(notifier.showing?.id).isEqualTo("north")
        assertThat(notifier.postedAlerts).hasSize(1)

        warnings.answer(WeatherAlerts.Clear)
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
        assertThat(notifier.showing).isNull()
    }

    @Test
    fun aWarningDowngradedBelowSevereLosesItsNotificationAndItsUpgradeAlertsAgain() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        checkAgain(repo, advisory("advisory-1", replacing = "storm-1"))
        assertThat(notifier.showing).isNull()
        assertThat(store.storedWarning).isNull()

        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-2", replacesIds = listOf("storm-1", "advisory-1")))
        assertThat(notifier.showing?.id).isEqualTo("storm-2")

        // Downgraded and upgraded again with no hike under way, when nothing is announced.
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(repo, advisory("advisory-2", replacing = "storm-2"))
        assertThat(notifier.showing).isNull()
        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-3", replacesIds = listOf("storm-2", "advisory-2")))
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        runCurrent()
        assertThat(notifier.showing?.id).isEqualTo("storm-3")
        assertThat(notifier.postedAlerts.map { it.first.id })
            .containsExactly("storm-1", "storm-2", "storm-3").inOrder()
    }

    @Test
    fun aWarningDowngradedBetweenHikesAlertsWhenItsGradeReturnsUnderTheSameId() = runTest {
        val storm = WeatherTestFixtures.severeAlert("storm-1")
        val repo = repository(backgroundScope)
        warnOf(storm)
        walkUnder(repo)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(repo, storm.copy(severity = WeatherAlertSeverity.MODERATE))
        checkAgain(repo, storm)
        assertThat(notifier.postedAlerts).hasSize(1)

        walkUnder(repo)

        assertThat(notifier.showing?.id).isEqualTo("storm-1")
        assertThat(notifier.postedAlerts).hasSize(2)
    }

    @Test
    fun aWarningDowngradedBetweenHikesAlertsWhenASevereIssueNamesOnlyTheFirst() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(repo, advisory("advisory-1", replacing = "storm-1"))
        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-2", replacesIds = listOf("storm-1")))
        assertThat(notifier.postedAlerts).hasSize(1)

        walkUnder(repo)

        assertThat(notifier.postedAlerts.map { it.first.id }).containsExactly("storm-1", "storm-2").inOrder()
    }

    @Test
    fun anOpenedWarningDowngradedSinceAlertsAgainOnAHikeStartedLater() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        repo.openWarning(tapped)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(repo, advisory("advisory-1", replacing = "storm-1"))
        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-2", replacesIds = listOf("storm-1")))

        // Another hike, whose watch learns only now what was opened before.
        repo.updateAlertSession(WeatherAlertSession.Recording)
        repo.pinToHiker(trailhead)
        runCurrent()

        assertThat(notifier.postedAlerts.map { it.first.id }).containsExactly("storm-1", "storm-2").inOrder()
    }

    @Test
    fun theMilderPartOfASplitWarningNearbyNeverRepeatsTheAlertForTheSevereOne() = runTest {
        // Across a zone border, 300 m north of the trailhead.
        val nearby = GeoCoordinate(trailhead.latitude + 0.0027, trailhead.longitude)
        val severePart = WeatherTestFixtures.severeAlert("storm-2", replacesIds = listOf("storm-1"))
        val milderPart = advisory("advisory-1", replacing = "storm-1")
        warnings.provider = { at -> WeatherAlerts.Active(listOf(if (at == nearby) milderPart else severePart)) }
        val repo = repository(backgroundScope)
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.hikerMoved(trailhead)
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(notifier.showing?.id).isEqualTo("storm-2")

        // 300 m south, the hiker keeps the trailhead's forecast beside that of the open place.
        repo.hikerMoved(GeoCoordinate(trailhead.latitude - 0.0027, trailhead.longitude))
        repo.focusOnPlace(nearby, "Flatirons")
        runCurrent()
        repeat(60) {
            clock.advanceBy(Duration.ofMinutes(1))
            repo.resumeRequests()
            runCurrent()
        }

        assertThat(warnings.requestedCoordinates.count { it == nearby }).isAtLeast(4)
        assertThat(warnings.requestedCoordinates.count { it == trailhead }).isAtLeast(4)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(severePart)
    }

    @Test
    fun theMilderPartOfASplitWarningAlertsOnceItTurnsSevereBetweenHikes() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-2", replacesIds = listOf("storm-1")))
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(repo, advisory("advisory-1", replacing = "storm-1"))
        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-3", replacesIds = listOf("storm-1", "advisory-1")))
        assertThat(notifier.postedAlerts).hasSize(1)

        walkUnder(repo)

        assertThat(notifier.postedAlerts.map { it.first.id }).containsExactly("storm-1", "storm-3").inOrder()
    }

    @Test
    fun aTapOnTheIssueJustReplacedCountsForItsUpdateToo() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-2", replacesIds = listOf("storm-1")))

        assertThat(repo.openWarning(tapped)).isNotNull()
        runCurrent()
        walkUnder(repository(backgroundScope))

        assertThat(store.storedWarning?.warning?.id).isEqualTo("storm-2")
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    @Test
    fun aTapOnTheIssueJustReplacedLeavesItsUpgradeUnread() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(
            repo,
            WeatherTestFixtures.severeAlert(
                id = "storm-2",
                severity = WeatherAlertSeverity.EXTREME,
                replacesIds = listOf("storm-1")
            )
        )

        assertThat(repo.openWarning(tapped)).isNotNull()
        runCurrent()
        walkUnder(repository(backgroundScope))

        assertThat(notifier.postedAlerts.map { it.first.id }).containsExactly("storm-1", "storm-2").inOrder()
    }

    @Test
    fun anUpgradeOfAWarningTheHikerOpenedIsStillAnnouncedByALaterProcess() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        repo.openWarning(tapped)
        // The upgrade is first seen with no hike under way, which announces nothing.
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(
            repo,
            WeatherTestFixtures.severeAlert(
                id = "storm-2",
                severity = WeatherAlertSeverity.EXTREME,
                replacesIds = listOf("storm-1")
            )
        )
        assertThat(notifier.postedAlerts).hasSize(1)

        walkUnder(repository(backgroundScope))

        assertThat(notifier.postedAlerts.map { it.first.id }).containsExactly("storm-1", "storm-2").inOrder()
    }

    @Test
    fun anExtensionNeverBringsBackANotificationTheHikerDismissedOrOpened() = runTest {
        val repo = repository(backgroundScope)
        val storm = WeatherTestFixtures.severeAlert("storm-1", endsAtEpochMillis = millisIn(Duration.ofHours(1)))
        warnOf(storm)
        walkUnder(repo)
        notifier.showing = null
        checkAgain(repo, storm.copy(endsAtEpochMillis = millisIn(Duration.ofHours(3))))
        assertThat(notifier.showing).isNull()

        repo.openWarning(tapped)
        checkAgain(repo, storm.copy(endsAtEpochMillis = millisIn(Duration.ofHours(5))))
        repository(backgroundScope).start()
        runCurrent()
        assertThat(notifier.showing).isNull()
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    @Test
    fun anUpdatedWarningStillStandsAndAnEndedOneDoesNot() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        val end = clock.nowEpochMillis() + Duration.ofHours(1).toMillis()
        warnOf(WeatherTestFixtures.severeAlert("storm-2", endsAtEpochMillis = end, replacesIds = listOf("storm-1")))
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
        // The notification is the update's now, and so is the tap.
        val updated = checkNotNull(notifier.showing)
        assertThat(updated.id).isEqualTo("storm-2")
        assertThat(repo.openWarning(tapped)).isEqualTo(updated)
        assertThat(repo.openWarning(updated)).isEqualTo(updated)

        clock.advanceBy(Duration.ofHours(2))
        assertThat(repo.openWarning(updated)).isNull()
        assertThat(store.storedWarning).isNull()
    }

    @Test
    fun anAnnouncementUnderWayStaysQuietOnceTheWarningWasOpenedButItsUpgradeIsPosted() = runTest {
        val slow = SlowNotifier()
        val repo = repository(backgroundScope, slow)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        assertThat(repo.openWarning(tapped)).isNotNull()
        slow.go.complete(Unit)
        runCurrent()
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
        assertThat(notifier.postedAlerts).isEmpty()

        val upgrade = WeatherTestFixtures.severeAlert(
            id = "storm-2",
            severity = WeatherAlertSeverity.EXTREME,
            replacesIds = listOf("storm-1")
        )
        val secondSlow = SlowNotifier()
        val second = repository(backgroundScope, secondSlow)
        warnOf(upgrade)
        walkUnder(second)
        clock.advanceBy(Duration.ofMinutes(2))
        second.refreshNow()
        runCurrent()
        second.openWarning(tapped)
        secondSlow.go.complete(Unit)
        runCurrent()
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(upgrade)
    }

    @Test
    fun anOpenedWarningIsNotAnnouncedAgainAfterTheProcessEndedButItsUpgradeIs() = runTest {
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        val first = repository(backgroundScope)
        walkUnder(first)
        first.openWarning(tapped)
        runCurrent()
        assertThat(notifier.postedAlerts).hasSize(1)

        clock.advanceBy(Duration.ofMinutes(20))
        val restarted = repository(backgroundScope)
        walkUnder(restarted)
        clock.advanceBy(Duration.ofMinutes(2))
        restarted.pinToHiker(trailhead)
        runCurrent()
        assertThat(notifier.postedAlerts).hasSize(1)

        warnOf(
            WeatherTestFixtures.severeAlert(
                id = "storm-2",
                severity = WeatherAlertSeverity.EXTREME,
                replacesIds = listOf("storm-1")
            )
        )
        clock.advanceBy(Duration.ofMinutes(2))
        restarted.refreshNow()
        runCurrent()
        assertThat(notifier.postedAlerts.map { it.first.id }).containsExactly("storm-1", "storm-2").inOrder()
    }

    @Test
    fun theForecastWhereAWarningWasCheckedIsTheTrailsOwnWhileThereIsNoConnection() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1"))
        walkUnder(repo)
        val trailReading = repo.badgeState.value.snapshot
        forecast.failWith()

        val shown = repo.placeForecast(WeatherSubject.Place(trailhead, "Flatirons")).toList().last()

        assertThat(shown.badgeState).isInstanceOf(WeatherBadgeState.Reading::class.java)
        assertThat(shown.badgeState.snapshot).isEqualTo(trailReading)
        assertThat(shown.refreshStatus).isEqualTo(WeatherRefreshStatus.FAILED)
    }
}
