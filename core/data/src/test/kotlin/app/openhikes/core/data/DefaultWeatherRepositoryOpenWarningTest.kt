package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertPolicy
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.FakeWeatherAlertSource
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeWeatherAlertNotifier
import app.openhikes.core.testing.android.FakeWeatherReadingStore
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What a tap on a severe-weather notification finds: whether the warning still stands, whatever the
 * app has looked at or lost since, and that it is not announced again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultWeatherRepositoryOpenWarningTest {
    private val trailhead = WeatherTestFixtures.THUMSEE_COORDINATE
    private val budapest = GeoCoordinate(47.4979, 19.0402)
    private val walkedHike = HikeId("walked")
    private val clock = TestClock(Instant.ofEpochMilli(WeatherTestFixtures.DEFAULT_NOW_MILLIS))
    private val forecast = FakeWeatherReadingSource {
        WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), alerts = WeatherAlerts.Unavailable)
    }
    private val warnings = FakeWeatherAlertSource()
    private val notifier = FakeWeatherAlertNotifier()
    private val store = FakeWeatherReadingStore()
    private val tapped = OpenedWeatherWarning(
        alert = WeatherTestFixtures.severeAlert("storm-1"),
        origin = WeatherAlertOrigin(trailhead, clock.nowEpochMillis()),
        placeName = "Flatirons"
    )

    private fun repository(scope: CoroutineScope, alertNotifier: WeatherAlertNotifier = notifier) =
        DefaultWeatherRepository(
            readingSource = AlertingWeatherReadingSource(forecastSource = forecast, alertSource = warnings),
            placeNameSource = FakeWeatherPlaceNameSource(),
            readingStore = store,
            alertNotifier = alertNotifier,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = scope,
            policy = WeatherPollingPolicy.Standard
        )

    private fun warnOf(vararg alerts: WeatherAlertSummary) = warnings.answer(WeatherAlerts.Active(alerts.toList()))

    private fun TestScope.walkUnder(repo: DefaultWeatherRepository) {
        repo.updateAlertSession(WeatherAlertSession.Walking(walkedHike))
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(trailhead))
        runCurrent()
    }

    private fun advisory(id: String, replacing: String) = WeatherTestFixtures.severeAlert(
        id = id,
        severity = WeatherAlertSeverity.MODERATE,
        replacesIds = listOf(replacing)
    )

    private fun millisIn(time: Duration): Long = clock.nowEpochMillis() + time.toMillis()

    /** The next check of the place [repo] shows, listing [alerts]. */
    private fun TestScope.checkAgain(repo: DefaultWeatherRepository, vararg alerts: WeatherAlertSummary) {
        warnOf(*alerts)
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
    }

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
    fun anOpenedWarningStaysQuietAfterRestartUntilItsExtendedEnd() = runTest {
        val repo = repository(backgroundScope)
        warnOf(WeatherTestFixtures.severeAlert("storm-1", endsAtEpochMillis = millisIn(Duration.ofHours(1))))
        walkUnder(repo)
        assertThat(repo.openWarning(checkNotNull(notifier.showing))).isNotNull()
        notifier.showing = null
        val newEnd = millisIn(Duration.ofHours(3))
        checkAgain(
            repo,
            WeatherTestFixtures.severeAlert("storm-2", endsAtEpochMillis = newEnd, replacesIds = listOf("storm-1"))
        )
        assertThat(notifier.postedAlerts).hasSize(1)

        clock.advanceBy(Duration.ofHours(2))
        walkUnder(repository(backgroundScope))

        assertThat(notifier.postedAlerts).hasSize(1)
        assertThat(notifier.showing).isNull()
        assertThat(store.storedWarning?.isRead).isTrue()
        assertThat(store.storedWarning?.warning?.id).isEqualTo("storm-2")
        assertThat(store.storedWarning?.warning?.endEpochMillis).isEqualTo(newEnd)

        clock.advanceBy(Duration.ofHours(1))
        repository(backgroundScope).start()
        runCurrent()
        assertThat(store.storedWarning).isNull()
    }

    @Test
    fun aMergedWarningEscalatesFromTheMostRecentlyObservedPartOfAnOpenedSplit() = runTest {
        val merged = mergeOpenedSplit(severeFirst = true)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, merged).inOrder()
    }

    @Test
    fun aMergedWarningStaysSilentWhenTheSeverePartWasObservedLast() = runTest {
        val merged = mergeOpenedSplit(severeFirst = false)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(merged)
        assertThat(store.storedWarning?.isRead).isTrue()
    }

    @Test
    fun aRefusedUpgradeAfterAMergeRemainsEligibleForRetry() = runTest {
        val merged = mergeOpenedSplit(severeFirst = true, refuseFirst = true)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, merged, merged).inOrder()
        assertThat(store.storedWarning?.isRead).isFalse()
    }

    @Test
    fun aSplitSeenOnAWalkStillEscalatesWhenItsForecastIsGoneAtRestart() = runTest {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        val north = tapped.alert.copy(id = "north", replacesIds = listOf(tapped.id))
        val south = advisory("south", replacing = tapped.id)
        checkAgain(repo, north, south)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(store.stored?.subject?.coordinate).isEqualTo(budapest)

        val merged = tapped.alert.copy(id = "merged", replacesIds = listOf(north.id, south.id))
        warnOf(merged)
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, merged).inOrder()
    }

    @Test
    fun aMergeWhileBrowsingEscalatesAtTheStartOfTheNextWalk() = runTest {
        val merged = mergeOpenedSplit(severeFirst = true, browsing = true)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, merged).inOrder()
    }

    @Test
    fun aMergeWhileBrowsingEscalatesEvenAfterRestart() = runTest {
        val merged = mergeOpenedSplit(severeFirst = true, browsing = true, restart = true)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, merged).inOrder()
    }

    @Test
    fun aMergeWhileBrowsingStaysQuietWhenTheSeverePartCameLast() = runTest {
        mergeOpenedSplit(severeFirst = false, browsing = true, restart = true)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert)
    }

    private suspend fun TestScope.mergeOpenedSplit(
        severeFirst: Boolean,
        refuseFirst: Boolean = false,
        browsing: Boolean = false,
        restart: Boolean = false
    ): WeatherAlertSummary {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        if (browsing) repo.updateAlertSession(WeatherAlertSession.Browsing)
        val severe = tapped.alert.copy(id = "north", replacesIds = listOf(tapped.id))
        val moderate = advisory("south", replacing = tapped.id)
        if (severeFirst) checkAgain(repo, severe, moderate) else checkAgain(repo, moderate, severe)
        val merged = tapped.alert.copy(id = "merged", replacesIds = listOf(severe.id, moderate.id))
        notifier.shouldSucceed = !refuseFirst
        checkAgain(repo, merged)
        if (refuseFirst) assertThat(store.storedWarning?.warning?.alert).isEqualTo(severe)
        notifier.shouldSucceed = true
        checkAgain(repo, merged)
        if (browsing) {
            assertThat(notifier.postedAlerts).hasSize(1)
            walkUnder(if (restart) repository(backgroundScope) else repo)
        }
        return merged
    }

    @Test
    fun aSavedTapFindsItsExtensionOfflineAfterTheOriginalEnd() = runTest {
        replayExtendedWarning(newId = tapped.id)
    }

    @Test
    fun aSavedTapFindsItsReplacementOfflineAfterTheOriginalEnd() = runTest {
        replayExtendedWarning(newId = "replacement")
    }

    @Test
    fun onlyTheLatestRevisionsOfAnOpenedWarningAreKept() = runTest {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        var previous = tapped.id
        val limit = WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT
        repeat(limit + 1) { index ->
            val next = tapped.alert.copy(id = "update-$index", replacesIds = listOf(previous))
            checkAgain(repo, next)
            previous = next.id
        }
        val history = checkNotNull(store.storedWarning).history
        assertThat(history.map { it.id }).containsExactlyElementsIn((1..limit).map { "update-$it" }).inOrder()
        assertThat(notifier.postedAlerts).hasSize(1)
    }

    @Test
    fun aSavedTapFollowsSuccessiveReplacementsOfflineAfterBothEarlierEnds() = runTest {
        replayExtendedWarning(newId = "latest", via = "middle")
    }

    private suspend fun TestScope.replayExtendedWarning(newId: String, via: String? = null) {
        val repo = repository(backgroundScope)
        val original = tapped.alert.copy(endsAtEpochMillis = millisIn(Duration.ofHours(1)))
        warnOf(original)
        walkUnder(repo)
        val tap = checkNotNull(notifier.showing)
        repo.openWarning(tap)
        if (via != null) {
            val middle = original.copy(
                id = via,
                replacesIds = listOf(original.id),
                endsAtEpochMillis = millisIn(Duration.ofHours(2))
            )
            checkAgain(repo, middle)
        }
        val extended = original.copy(
            id = newId,
            replacesIds = if (newId == original.id) emptyList() else listOf(via ?: original.id),
            endsAtEpochMillis = millisIn(Duration.ofHours(3))
        )
        checkAgain(repo, extended)
        switchPlaceAndGoOffline(repo)
        clock.advanceBy(Duration.ofMinutes(150))

        assertThat(repository(backgroundScope).openWarning(tap)?.alert).isEqualTo(extended)
        runCurrent()
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(extended)
        assertThat(store.storedWarning?.isRead).isTrue()
    }

    @Test
    fun anUnchangedWarningKeepsItsLastSuccessfulCheckWhenTheForecastMovesOn() = runTest {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        clock.advanceBy(Duration.ofMinutes(38))
        checkAgain(repo, tapped.alert)
        val checked = clock.nowEpochMillis()
        warnings.failWith()
        clock.advanceBy(Duration.ofMinutes(2))
        repo.refreshNow()
        runCurrent()
        switchPlaceAndGoOffline(repo)
        clock.advanceBy(Duration.ofMinutes(3))

        val opened = repository(backgroundScope).openWarning(tapped)
        assertThat(opened?.origin?.checkedAtEpochMillis).isEqualTo(checked)
        runCurrent()
        assertThat(store.storedWarning?.warning?.origin?.checkedAtEpochMillis).isEqualTo(checked)
    }

    private fun TestScope.switchPlaceAndGoOffline(repo: DefaultWeatherRepository) {
        warnings.answer(WeatherAlerts.Clear)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(store.stored?.subject?.coordinate).isEqualTo(budapest)
        forecast.failWith()
    }

    @Test
    fun anOpenedWarningReissuedBetweenHikesStaysQuietButANewStormAlerts() = runTest {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-2", replacesIds = listOf("storm-1")))
        checkAgain(repo, WeatherTestFixtures.severeAlert("storm-3", replacesIds = listOf("storm-2")))

        repo.updateAlertSession(WeatherAlertSession.Recording)
        repo.pinToHiker(trailhead)
        runCurrent()
        assertThat(notifier.postedAlerts).hasSize(1)

        checkAgain(repo, WeatherTestFixtures.severeAlert("another-storm"))
        assertThat(notifier.postedAlerts.map { it.first.id }).containsExactly("storm-1", "another-storm").inOrder()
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
