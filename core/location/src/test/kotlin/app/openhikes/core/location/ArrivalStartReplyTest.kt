package app.openhikes.core.location

import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
internal class ArrivalStartReplyTest : BackgroundTrailFixture() {
    @Test
    fun rearmingWithoutBackgroundAccessStopsAnArrivalAlreadyInProgress() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        access.access = BackgroundLocationAccess.WHILE_IN_USE
        tracker.rearm()

        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.isRunning).isFalse()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun losingBackgroundAccessDismissesTheConfirmationOnRefresh() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        access.access = BackgroundLocationAccess.WHILE_IN_USE
        tracker.refreshAccess()
        testScheduler.runCurrent()

        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.isRunning).isFalse()
        assertThat(giveUpAlarm.scheduledAt).isNull()
        assertThat(controller.startByHand(hike.id)).isTrue()
    }

    @Test
    fun losingBackgroundAccessBeforeTheConfirmingFixSkipsTheCheckpoint() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val writing = CompletableDeferred<Unit>()
        hikeRepository.nextPersistGate = writing
        access.access = BackgroundLocationAccess.WHILE_IN_USE
        walkAlong(300.0, 400.0, 500.0, 600.0)

        assertThat(hikeRepository.nextPersistGate).isSameInstanceAs(writing)
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.isRunning).isFalse()
    }

    @Test
    fun losingBackgroundAccessWhileTheCheckpointWaitsPreventsCommitEvenWithoutRefresh() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val writing = CompletableDeferred<Unit>()
        hikeRepository.nextPersistGate = writing
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(hikeRepository.nextPersistGate).isNull()

        access.access = BackgroundLocationAccess.WHILE_IN_USE
        writing.complete(Unit)
        testScheduler.runCurrent()

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.openWalk(hike.id)).isNull()
        assertThat(serviceBridge.isRunning).isFalse()
    }

    @Test
    fun aServiceGrantAfterRestoreLeavesTheNextArrivalAvailable() = runTest {
        restoreDuringServiceStart(refused = false)
    }

    @Test
    fun aServiceRefusalAfterRestoreDoesNotNotifyOrStandDown() = runTest {
        restoreDuringServiceStart(refused = true)
    }

    private suspend fun TestScope.restoreDuringServiceStart(refused: Boolean) {
        val (controller, tracker) = createArmedTracker()
        val reply = CompletableDeferred<Unit>()
        serviceBridge.onEnsureStarted = { reply.await() }
        val delivery = async { tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3])) }
        testScheduler.runCurrent()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        restoreSameLine()
        if (refused) serviceBridge.nextEnsureStartedError = IllegalStateException()
        reply.complete(Unit)
        delivery.await()
        assertFreshArrival(controller, tracker)
    }

    @Test
    fun aRegistrationGrantAfterRestoreLeavesTheNextArrivalAvailable() = runTest {
        restoreDuringRegistration(LocationRegistrationResult.Registered)
    }

    @Test
    fun aRegistrationRefusalAfterRestoreDoesNotNotifyOrStandDown() = runTest {
        restoreDuringRegistration(LocationRegistrationResult.ProviderUnavailable())
    }

    private suspend fun TestScope.restoreDuringRegistration(result: LocationRegistrationResult) {
        val (controller, tracker) = createArmedTracker()
        // Registration is synchronous. Replace the row inside the request, just before it returns.
        locationFeed.startRegistrationResult = {
            restoreSameLine()
            result
        }
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
        assertFreshArrival(controller, tracker)
    }

    private fun restoreSameLine() {
        // Room can conflate deletion and restoration into a single identical snapshot.
        hikeRepository.restoreHike(hike)
    }

    private suspend fun TestScope.assertFreshArrival(
        controller: DefaultTrailWalkController,
        tracker: BackgroundTrailTracker
    ) {
        assertThat(notifier.notified).isEmpty()
        assertThat(store.stored?.seenAway).isTrue()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.isRunning).isFalse()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(giveUpAlarm.scheduledAt).isNull()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.walkedHikeId).isEqualTo(hike.id)
    }

    @Test
    fun aRestoreBetweenTheControllerReplyAndTheTrackerDoesNotSpendTheArrival() = runTest {
        wrapController = { controller ->
            object : TrailWalkController by controller {
                override suspend fun confirmArrival(hike: Hike, generation: Long?): TrailArrivalStart {
                    val result = controller.confirmArrival(hike, generation)
                    assertThat(result).isEqualTo(TrailArrivalStart.SERVICE_REFUSED)
                    restoreSameLine()
                    return result
                }
            }
        }
        val (_, tracker) = createArmedTracker()
        serviceBridge.nextEnsureStartedError = IllegalStateException()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(notifier.notified).isEmpty()
        assertThat(store.stored?.seenAway).isTrue()
    }

    @Test
    fun aHiddenSelectionReturningDuringServiceStartKeepsTheArrivalAvailable() = runTest {
        val (controller, tracker) = createArmedTracker()
        controller.selectForegroundHike(HikeId("other"))
        controller.onAppBackgrounded()
        serviceBridge.onEnsureStarted = { controller.onAppForegrounded() }
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(store.stored?.seenAway).isTrue()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
    }

    @Test
    fun aServiceRefusalAfterLosingBackgroundAccessDoesNotNotify() = runTest {
        val (_, tracker) = createArmedTracker()
        serviceBridge.onEnsureStarted = { access.access = BackgroundLocationAccess.WHILE_IN_USE }
        serviceBridge.nextEnsureStartedError = IllegalStateException()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(notifier.notified).isEmpty()
        assertThat(store.stored?.seenAway).isTrue()
    }

    @Test
    fun aRegistrationRefusalAfterLosingNotificationsDoesNotStandDown() = runTest {
        val (_, tracker) = createArmedTracker()
        locationFeed.startRegistrationResult = {
            allowances.allowances = allowances.allowances.copy(notifications = false)
            LocationRegistrationResult.ProviderUnavailable()
        }
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(notifier.notified).isEmpty()
        assertThat(store.stored?.seenAway).isTrue()
    }

    @Test
    fun aServiceRefusalAfterSelectingAnotherTrailDoesNotNotify() = runTest {
        val (controller, tracker) = createArmedTracker()
        serviceBridge.onEnsureStarted = { controller.selectForegroundHike(HikeId("other")) }
        serviceBridge.nextEnsureStartedError = IllegalStateException()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(notifier.notified).isEmpty()
        assertThat(store.stored?.seenAway).isTrue()
    }

    @Test
    fun aRegistrationGrantAfterLosingFinePermissionIsIgnored() = runTest {
        val (controller, tracker) = createArmedTracker()
        locationFeed.startRegistrationResult = {
            locationFeed.setPermission(LocationPermissionStatus.GRANTED_COARSE)
            LocationRegistrationResult.Registered
        }
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(store.stored?.seenAway).isTrue()
        assertThat(locationFeed.activeProfile.value).isNull()
    }
}
