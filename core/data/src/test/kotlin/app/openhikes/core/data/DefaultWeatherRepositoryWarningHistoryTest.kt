package app.openhikes.core.data

import app.openhikes.core.model.WeatherAlertPolicy
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Same-grade updates, split warnings and the notification a hiker returns to after a restart. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DefaultWeatherRepositoryWarningHistoryTest : WeatherWarningFixture() {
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
    fun aMergeUpgradesTheRevisedMilderPartAfterTheForecastMovesOnAndTheProcessRestarts() = runTest {
        val merged = mergeRevisedSplitAfterRestart(reviseSevereLast = false)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, merged).inOrder()
        assertThat(store.storedWarning?.isRead).isFalse()
    }

    @Test
    fun aMergeStaysQuietAfterRestartWhenTheSeverePartWasRevisedLast() = runTest {
        val merged = mergeRevisedSplitAfterRestart(reviseSevereLast = true)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(merged)
        assertThat(store.storedWarning?.isRead).isTrue()
    }

    private suspend fun TestScope.mergeRevisedSplitAfterRestart(reviseSevereLast: Boolean): WeatherAlertSummary {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        val north = tapped.alert.copy(id = "north", replacesIds = listOf(tapped.id))
        val south = advisory("south", replacing = tapped.id)
        checkAgain(repo, north, south)
        val revised = advisory("south-2", replacing = south.id)
        val latest = if (reviseSevereLast) north.copy(id = "north-2", replacesIds = listOf(north.id)) else north
        checkAgain(repo, revised, latest, advisory("unrelated", replacing = "other"))
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        warnOf(latest, advisory("elsewhere", replacing = revised.id))
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(store.stored?.subject?.coordinate).isEqualTo(budapest)
        if (reviseSevereLast) {
            assertThat(checkNotNull(store.storedWarning).history.map { it.id })
                .containsExactly(tapped.id, north.id, south.id, revised.id, latest.id).inOrder()
        }
        val merged = tapped.alert.copy(id = "merged", replacesIds = listOf(latest.id, revised.id))
        warnOf(merged)
        walkUnder(repository(backgroundScope))
        return merged
    }

    @Test
    fun aMergeUpgradesASameIdDowngradeWhileBrowsing() = runTest {
        mergeAfterDowngrade(southLast = true, restart = false)
    }

    @Test
    fun aMergeUpgradesASameIdDowngradeWhileBrowsingEvenAfterRestart() = runTest {
        mergeAfterDowngrade(southLast = true, restart = true)
    }

    @Test
    fun aSameIdDowngradeKeepsItsOriginalPositionAfterRestart() = runTest {
        mergeAfterDowngrade(southLast = false, restart = true)
    }

    private suspend fun TestScope.mergeAfterDowngrade(southLast: Boolean, restart: Boolean) {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        val north = tapped.alert.copy(id = "north", replacesIds = listOf(tapped.id))
        val south = north.copy(id = "south")
        if (southLast) checkAgain(repo, north, south) else checkAgain(repo, south, north)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        checkAgain(repo, north, advisory(south.id, replacing = tapped.id))
        val merged = tapped.alert.copy(id = "merged", replacesIds = listOf(north.id, south.id))
        checkAgain(repo, merged)
        assertThat(notifier.postedAlerts).hasSize(1)
        walkUnder(if (restart) repository(backgroundScope) else repo)
        if (southLast) {
            assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, merged).inOrder()
        } else {
            assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert)
        }
    }

    @Test
    fun aLateTapCannotRaiseTheGradeOfADowngradedBranch() = runTest {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        val north = tapped.alert.copy(id = "north", replacesIds = listOf(tapped.id))
        checkAgain(repo, north, advisory(tapped.id, replacing = "earlier"))
        repo.openWarning(tapped)
        val upgrade = tapped.alert.copy(id = "upgrade", replacesIds = listOf(tapped.id))
        checkAgain(repo, north, upgrade)

        walkUnder(repo)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, upgrade).inOrder()
    }

    @Test
    fun aRevisedSiblingAloneCanCarryTheOpenedWarning() = runTest {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        val north = tapped.alert.copy(id = "north", replacesIds = listOf(tapped.id))
        val south = north.copy(id = "south")
        checkAgain(repo, north, south)
        val revised = south.copy(id = "south-2", replacesIds = listOf(south.id))
        checkAgain(repo, revised)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(revised)
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert)
    }

    @Test
    fun aRevisedSevereSiblingStaysQuietAfterRestart() = runTest {
        val (north, revised) = reviseSplit(downgrade = false)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(north)
        warnOf(north, revised)
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert)
    }

    @Test
    fun aRevisedSevereSiblingStaysQuietAfterTheOtherBranchExpires() = runTest {
        val (_, revised) = reviseSplit(downgrade = false, extension = Duration.ofHours(6))
        clock.advanceBy(Duration.ofHours(4))
        warnOf(revised)
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert)
        assertThat(store.storedWarning?.warning?.alert).isEqualTo(revised)
        clock.advanceBy(Duration.ofHours(2))
        repository(backgroundScope).start()
        runCurrent()
        assertThat(store.storedWarning).isNull()
    }

    @Test
    fun aMergeUpgradesADowngradedSevereSiblingAfterRestart() = runTest {
        val (north, revised) = reviseSplit(downgrade = true)
        val merged = tapped.alert.copy(id = "merged", replacesIds = listOf(north.id, revised.id))
        warnOf(merged)
        walkUnder(repository(backgroundScope))
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, merged).inOrder()
    }

    @Test
    fun browsingNeverMarksAnUpgradedSiblingOrAnUnrelatedStormAsOpened() = runTest {
        val (north, revised) = reviseSplit(downgrade = true)
        val upgrade = tapped.alert.copy(id = "south-3", replacesIds = listOf(revised.id))
        val unrelated = tapped.alert.copy(id = "unrelated")
        val repo = repository(backgroundScope)
        warnOf(north, upgrade, unrelated)
        repo.focusOnTrail(walkedHike, "Flatirons", listOf(trailhead))
        runCurrent()
        assertThat(checkNotNull(store.storedWarning).history.map { it.id })
            .containsExactly(tapped.id, north.id, "south", revised.id).inOrder()

        walkUnder(repo)
        assertThat(notifier.postedAlerts.map { it.first }).containsExactly(tapped.alert, upgrade).inOrder()
    }

    private suspend fun TestScope.reviseSplit(
        downgrade: Boolean,
        extension: Duration? = null
    ): Pair<WeatherAlertSummary, WeatherAlertSummary> {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        val north = tapped.alert.copy(
            id = "north",
            replacesIds = listOf(tapped.id),
            endsAtEpochMillis = millisIn(Duration.ofHours(3))
        )
        val south = north.copy(id = "south", endsAtEpochMillis = millisIn(Duration.ofHours(1)))
        checkAgain(repo, north, south)
        val revised = if (downgrade) {
            advisory("south-2", replacing = south.id)
        } else {
            south.copy(
                id = "south-2",
                replacesIds = listOf(south.id),
                endsAtEpochMillis = extension?.let(::millisIn) ?: south.endsAtEpochMillis
            )
        }
        checkAgain(repo, north, revised)
        assertThat(notifier.postedAlerts).hasSize(1)
        if (downgrade) assertThat(store.storedWarning?.warning?.alert).isEqualTo(north)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        repo.focusOnPlace(budapest, "Budapest")
        runCurrent()
        assertThat(store.stored?.subject?.coordinate).isEqualTo(budapest)
        return north to revised
    }

    @Test
    fun manyMilderRevisionsKeepTheSevereIssueInItsOriginalPositionWithinTheLimit() = runTest {
        val repo = repository(backgroundScope)
        warnOf(tapped.alert)
        walkUnder(repo)
        repo.openWarning(tapped)
        repo.updateAlertSession(WeatherAlertSession.Browsing)
        val north = tapped.alert.copy(id = "north", replacesIds = listOf(tapped.id))
        var south = advisory("south", replacing = tapped.id)
        checkAgain(repo, north, south)
        val limit = WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT
        repeat(limit) { index ->
            south = advisory("south-$index", replacing = south.id)
            checkAgain(repo, north, south)
        }
        val expected = listOf(tapped.id, north.id) + (2 until limit).map { "south-$it" }
        val history = checkNotNull(store.storedWarning).history
        assertThat(history.map { it.id }).containsExactlyElementsIn(expected).inOrder()
        repo.updateAlertSession(WeatherAlertSession.Recording)
        repo.pinToHiker(trailhead)
        runCurrent()
        assertThat(notifier.postedAlerts).hasSize(1)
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
    fun theOpenedIdAndItsLatestRevisionsAreKept() = runTest {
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
        val expected = listOf(tapped.id) + (2..limit).map { "update-$it" }
        assertThat(history.map { it.id }).containsExactlyElementsIn(expected).inOrder()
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
}
