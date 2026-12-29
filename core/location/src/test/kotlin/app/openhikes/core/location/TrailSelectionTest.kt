package app.openhikes.core.location

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
internal class TrailSelectionTest : BackgroundTrailFixture() {
    @Test
    fun anotherDetailStillLoadingRejectsAnAlreadyReadArrival() = runTest {
        val controller = deliverAfterSelection {
            onAppForegrounded()
            selectForegroundHike(HikeId("other"))
            detachForegroundHike(hike.id)
        }
        val other = hike.copy(id = HikeId("other"), route = hike.route.reversed())
        controller.attachForegroundHike(other, RouteProfile.from(other.route))
        assertThat(controller.confirmArrival(other)).isEqualTo(TrailArrivalStart.CONFIRMING)
    }

    @Test
    fun theSameDetailStillLoadingNeedsAConfirmedLine() = runTest {
        val controller = deliverAfterSelection {
            onAppForegrounded()
            selectForegroundHike(hike.id)
        }
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
    }

    @Test
    fun anEditRejectsTheEarlierLineAfterClosingTheDetail() = runTest {
        val edited = hike.copy(route = hike.route.reversed())
        val controller = deliverAfterSelection {
            onAppForegrounded()
            attachForegroundHike(hike, profile)
            hikeRepository.replaceHikes(listOf(edited))
            onHikeRouteChanged(hike.id, edited.route)
            detachForegroundHike(hike.id)
        }
        assertThat(controller.confirmArrival(edited)).isEqualTo(TrailArrivalStart.CONFIRMING)
    }

    @Test
    fun aDriveCommitRejectsAnEarlierDeliveryEvenBeforeTheControllerHearsOfTheChange() = runTest {
        val edited = hike.copy(route = hike.route.reversed())
        val controller = deliverAfterSelection {
            hikeRepository.commitRoute(edited)
            onAppBackgrounded()
        }
        assertThat(controller.confirmArrival(edited)).isEqualTo(TrailArrivalStart.CONFIRMING)
    }

    @Test
    fun anEditRejectsTheEarlierLineAfterPressingHome() = runTest {
        val edited = hike.copy(route = hike.route.reversed())
        val controller = deliverAfterSelection {
            onAppForegrounded()
            attachForegroundHike(hike, profile)
            hikeRepository.replaceHikes(listOf(edited))
            onHikeRouteChanged(hike.id, edited.route)
            onAppBackgrounded()
        }
        assertThat(controller.confirmArrival(edited)).isEqualTo(TrailArrivalStart.CONFIRMING)
    }

    @Test
    fun openingNearTrailKeepsTheDeadlineAndDepartureEvidenceWhileTheDetailLoads() = runTest {
        val (controller, tracker) = armedWithOtherDetail()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val arrival = checkNotNull(controller.sessionState.value.arrivingTrail)
        val deadline = checkNotNull(giveUpAlarm.scheduledAt)
        walkAlong(300.0)
        controller.selectForegroundHike(hike.id)
        controller.onAppForegrounded()
        runCurrent()
        assertThat(controller.sessionState.value.arrivingTrail).isEqualTo(arrival)
        walkAlong(400.0)
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(controller.sessionState.value.arrivingTrail).isEqualTo(arrival)
        assertThat(giveUpAlarm.scheduledAt).isEqualTo(deadline)
        walkAlong(500.0)
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
    }

    @Test
    fun selectingTheSameTrailWhileAndroidStartsItsServiceKeepsTheArrival() = runTest {
        val controller = duringServiceStart {
            selectForegroundHike(hike.id)
            onAppForegrounded()
        }
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        assertThat(store.stored?.seenAway).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)
    }

    @Test
    fun anArrivalCanFinishConfirmingBeforeItsSelectedDetailLoads() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        controller.onAppForegrounded()
        controller.selectForegroundHike(hike.id)
        runCurrent()
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
    }

    @Test
    fun selectingTheSameTrailDuringItsFirstArrivalCheckpointKeepsTheWalk() = runTest {
        val controller = callbackDuringCheckpoint {
            selectForegroundHike(hike.id)
            onAppForegrounded()
        }
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
    }

    @Test
    fun selectingTheSameTrailAfterARestoreEndsTheEarlierArrivalEvenOnTheSameLine() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        controller.onAppForegrounded()
        hikeRepository.restoreHike(hike)
        controller.selectForegroundHike(hike.id)
        runCurrent()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
    }

    @Test
    fun selectingTheSameTrailAfterAnEditEndsTheEarlierArrivalBeforeTheCallback() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        controller.onAppForegrounded()
        hikeRepository.commitRoute(hike.copy(route = hike.route.reversed()))
        controller.selectForegroundHike(hike.id)
        runCurrent()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
    }

    @Test
    fun openingAnotherDetailEndsAnExistingArrivalBeforeItsProfileIsReady() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        controller.onAppForegrounded()
        controller.selectForegroundHike(HikeId("other"))
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        controller.detachForegroundHike(HikeId("other"))
        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
    }

    @Test
    fun aSelectionWhileAndroidStartsTheServiceDoesNotSpendTheEarlierArrival() = runTest {
        val controller = duringServiceStart { selectForegroundHike(HikeId("other")) }
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(store.stored?.seenAway).isTrue()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
    }

    @Test
    fun refreshingAHiddenDetailKeepsTheArrivalAndItsDepartureEvidence() = runTest {
        val (controller, tracker) = armedWithOtherDetail()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val arrival = checkNotNull(controller.sessionState.value.arrivingTrail)
        val deadline = checkNotNull(giveUpAlarm.scheduledAt)
        walkAlong(300.0, 400.0)
        val renamed = checkNotNull(controller.openedTrail.value).hike.copy(customName = "Summit")
        hikeRepository.replaceHikes(listOf(hike, renamed))
        controller.attachForegroundHike(renamed, RouteProfile.from(renamed.route))
        assertThat(controller.openedTrail.value?.hike).isEqualTo(renamed)
        assertThat(controller.sessionState.value.arrivingTrail).isEqualTo(arrival)
        assertThat(giveUpAlarm.scheduledAt).isEqualTo(deadline)
        walkAlong(500.0)
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)
    }

    @Test
    fun aHiddenRefreshOfTheArrivingTrailStillInvalidatesItsOldLine() = runTest {
        val (controller, tracker) = createTracker()
        controller.attachForegroundHike(hike, profile)
        controller.onAppBackgrounded()
        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL))
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        val edited = hike.copy(route = hike.route.reversed())
        hikeRepository.replaceHikes(listOf(edited))
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
    }

    @Test
    fun aReplacementOfADeletedHiddenDetailOnlyConflictsWhenItReturns() = runTest {
        val (controller, tracker) = armedWithOtherDetail()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val arrival = checkNotNull(controller.sessionState.value.arrivingTrail)
        val other = checkNotNull(controller.openedTrail.value).hike
        hikeRepository.replaceHikes(listOf(hike))
        controller.detachForegroundHike(other.id)
        controller.onHikeDeleted(other.id)
        assertThat(controller.openedTrail.value).isNull()
        assertThat(controller.sessionState.value.arrivingTrail).isEqualTo(arrival)

        val restored = other.copy(route = other.route.dropLast(1))
        hikeRepository.restoreHike(restored)
        hikeRepository.replaceHikes(listOf(hike, restored))
        controller.attachForegroundHike(other, RouteProfile.from(other.route))
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(restored)
        assertThat(controller.sessionState.value.arrivingTrail).isEqualTo(arrival)
        controller.onAppForegrounded()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
    }

    @Test
    fun aHiddenRefreshWhileAndroidStartsTheServiceKeepsTheArrival() = runTest {
        val controller = duringServiceStart {
            val other = checkNotNull(openedTrail.value).hike
            attachForegroundHike(other, RouteProfile.from(other.route))
        }
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        assertThat(store.stored?.seenAway).isFalse()
    }

    @Test
    fun aHiddenRefreshDuringTheFirstCheckpointKeepsTheWalk() = runTest {
        val controller = callbackDuringCheckpoint {
            val other = checkNotNull(openedTrail.value).hike
            attachForegroundHike(other, RouteProfile.from(other.route))
        }
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
    }

    @Test
    fun openingNearTrailAfterAQueuedHiddenRefreshKeepsTheServiceAndArrival() = runTest {
        val controller = duringServiceStart {
            val other = checkNotNull(openedTrail.value).hike
            detachForegroundHike(other.id)
            attachForegroundHike(other, RouteProfile.from(other.route))
            selectForegroundHike(hike.id)
            onAppForegrounded()
        }
        runCurrent()
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)
    }

    @Test
    fun openingNearTrailAfterQueuedHiddenRefreshesKeepsTheFirstCheckpoint() = runTest {
        val controller = callbackDuringCheckpoint {
            val other = checkNotNull(openedTrail.value).hike
            repeat(2) { attachForegroundHike(other, RouteProfile.from(other.route)) }
            onAppForegrounded()
            selectForegroundHike(hike.id)
        }
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
    }

    @Test
    fun returningToTheRefreshedDetailInsteadStillPreventsTheFirstCheckpoint() = runTest {
        val controller = callbackDuringCheckpoint {
            val other = checkNotNull(openedTrail.value).hike
            attachForegroundHike(other, RouteProfile.from(other.route))
            onAppForegrounded()
        }
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.openWalk(hike.id)).isNull()
    }

    @Test
    fun aHiddenDetailOnlyConflictsWithAnArrivalWhenItReturnsToTheScreen() = runTest {
        val (controller, tracker) = armedWithOtherDetail()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        controller.onAppForegrounded()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
    }

    @Test
    fun aSelectionDuringTheFirstArrivalCheckpointPreventsTheWalk() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val gate = CompletableDeferred<Unit>()
        hikeRepository.nextPersistGate = gate
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(hikeRepository.nextPersistGate).isNull()
        controller.onAppForegrounded()
        controller.selectForegroundHike(HikeId("other"))
        gate.complete(Unit)
        runCurrent()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.openWalk(hike.id)).isNull()
    }

    @Test
    fun returningToALoadedTrailThenLeavingBeforeTheFirstCheckpointPreventsTheWalk() = runTest {
        val (controller, tracker) = armedWithOtherDetail()
        val retained = checkNotNull(controller.openedTrail.value).hike
        controller.attachForegroundHike(hike, profile)
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val gate = CompletableDeferred<Unit>()
        hikeRepository.nextPersistGate = gate
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(hikeRepository.nextPersistGate).isNull()
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()

        controller.onAppForegrounded()
        controller.selectForegroundHike(retained.id)
        controller.attachForegroundHike(retained, RouteProfile.from(retained.route))
        controller.onAppBackgrounded()
        gate.complete(Unit)
        runCurrent()

        assertThat(controller.openedTrail.value?.hike).isEqualTo(retained)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.openWalk(hike.id)).isNull()
        assertThat(serviceBridge.isRunning).isFalse()
    }

    @Test
    fun aRearmedArrivalUsesTheNewLineBeforeItsEditCallback() = runTest {
        // Reusing the service must retain this non-null generation through the first checkpoint.
        hikeRepository.restoreHike(hike)
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val old = checkNotNull(controller.sessionState.value.arrivingTrail)
        val deadline = checkNotNull(giveUpAlarm.scheduledAt)
        walkAlong(300.0, 400.0)
        val edited = hike.copy(route = hike.route.dropLast(1))
        hikeRepository.commitRoute(edited)
        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL))
        assertThat(store.stored?.seenAway).isTrue()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(store.stored?.seenAway).isFalse()
        val current = checkNotNull(controller.sessionState.value.arrivingTrail)
        assertThat(current.arrivalId).isNotEqualTo(old.arrivalId)
        assertThat(checkNotNull(giveUpAlarm.scheduledAt)).isGreaterThan(deadline)
        assertThat(controller.dismissArrival(hike.id, old.arrivalId)).isFalse()
        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.NOT_STARTED)
        assertThat(controller.confirmArrival(edited)).isEqualTo(TrailArrivalStart.CONFIRMING)
        controller.onHikeRouteChanged(hike.id, edited.route)
        assertThat(controller.sessionState.value.arrivingTrail).isEqualTo(current)
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        walkAlong(500.0, 600.0)
        assertThat(hikeRepository.openWalk(hike.id)).isNull()
        walkAlong(700.0, 800.0)
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(edited.route)).isTrue()
    }

    @Test
    fun aCommittedLineCanConfirmAfterLeavingAnUnverifiedDetail() = runTest {
        val (controller, tracker) = createArmedTracker()
        val edited = hike.copy(route = hike.route.reversed())
        hikeRepository.commitRoute(edited)
        controller.onHikeRouteChanged(hike.id, edited.route)
        controller.onAppForegrounded()
        hikeRepository.nextHikeReadFailure = IOException("Storage unavailable")
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(hikeRepository.nextHikeReadFailure).isNull()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(store.stored?.seenAway).isTrue()
        controller.onAppBackgrounded()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        assertThat(store.stored?.seenAway).isFalse()
    }

    @Test
    fun aHeldDetailVerificationKeepsTheMatchingArrivalThatBeganOffScreen() = runTest {
        val (controller, tracker) = createArmedTracker()
        val edited = hike.copy(route = hike.route.reversed())
        hikeRepository.commitRoute(edited)
        controller.onAppForegrounded()
        val gate = CompletableDeferred<Unit>()
        hikeRepository.nextHikeReadGate = gate
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(hikeRepository.nextHikeReadGate).isNull()
        controller.onAppBackgrounded()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val current = checkNotNull(controller.sessionState.value.arrivingTrail)
        gate.complete(Unit)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(edited)
        assertThat(controller.sessionState.value.arrivingTrail).isEqualTo(current)
    }

    @Test
    fun aPreviousEditCallbackDoesNotBlockTheNextCommittedArrival() = runTest {
        val (controller, tracker) = createArmedTracker()
        hikeRepository.commitRoute(hike)
        controller.onHikeRouteChanged(hike.id, hike.route)
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val old = checkNotNull(controller.sessionState.value.arrivingTrail)
        hikeRepository.commitRoute(hike.copy(route = hike.route.reversed()))
        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL))
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(store.stored?.seenAway).isFalse()
        assertThat(checkNotNull(controller.sessionState.value.arrivingTrail).arrivalId).isNotEqualTo(old.arrivalId)
    }

    @Test
    fun aDelayedCallbackKeepsTheArrivalOnTheCommittedLine() = runTest {
        val (controller, tracker) = createArmedTracker()
        hikeRepository.commitRoute(hike)
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(store.stored?.seenAway).isFalse()
        val arrival = checkNotNull(controller.sessionState.value.arrivingTrail)
        controller.onHikeRouteChanged(hike.id, hike.route)
        assertThat(controller.sessionState.value.arrivingTrail).isEqualTo(arrival)
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
    }

    @Test
    fun aMatchingCallbackWhileAndroidStartsTheServiceKeepsTheArrival() = runTest {
        hikeRepository.commitRoute(hike)
        val controller = duringServiceStart { onHikeRouteChanged(hike.id, hike.route) }
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        assertThat(store.stored?.seenAway).isFalse()
    }

    @Test
    fun anEditWhileAndroidStartsTheServiceDoesNotSpendTheEarlierArrival() = runTest {
        val controller = duringServiceStart { hikeRepository.commitRoute(hike.copy(route = hike.route.reversed())) }
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(store.stored?.seenAway).isTrue()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
    }

    @Test
    fun aMatchingCallbackDuringTheFirstArrivalCheckpointKeepsTheWalk() = runTest {
        val controller = callbackDuringCheckpoint { onHikeRouteChanged(hike.id, hike.route) }
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
    }

    @Test
    fun aSupersededCallbackDuringTheFirstArrivalCheckpointKeepsTheWalk() = runTest {
        val controller = callbackDuringCheckpoint { onHikeRouteChanged(hike.id, hike.route.reversed()) }
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(hikeRepository.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
    }

    @Test
    fun aReplacementDuringTheFirstArrivalCheckpointWithdrawsTheWalk() = runTest {
        val controller = callbackDuringCheckpoint {
            val replacement = hike.copy(route = hike.route.reversed())
            hikeRepository.commitRoute(replacement)
            onHikeRouteChanged(hike.id, replacement.route)
        }
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.openWalk(hike.id)).isNull()
    }

    private suspend fun TestScope.armedWithOtherDetail(): Pair<DefaultTrailWalkController, BackgroundTrailTracker> {
        val (controller, tracker) = createArmedTracker()
        val other = hike.copy(id = HikeId("other"), autoFollowEnabled = false, route = hike.route.reversed())
        hikeRepository.replaceHikes(listOf(hike, other))
        controller.attachForegroundHike(other, RouteProfile.from(other.route))
        assertThat(controller.openedTrail.value?.hike).isEqualTo(other)
        assertThat(store.stored?.hikeId).isEqualTo(hike.id)
        controller.onAppBackgrounded()
        return controller to tracker
    }

    private suspend fun TestScope.duringServiceStart(
        change: DefaultTrailWalkController.() -> Unit
    ): DefaultTrailWalkController {
        val (controller, tracker) = armedWithOtherDetail()
        val reply = CompletableDeferred<Unit>()
        serviceBridge.onEnsureStarted = { reply.await() }
        val delivery = async { tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3])) }
        runCurrent()
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        controller.change()
        reply.complete(Unit)
        delivery.await()
        return controller
    }

    private suspend fun TestScope.callbackDuringCheckpoint(
        callback: DefaultTrailWalkController.() -> Unit
    ): DefaultTrailWalkController {
        val (controller, tracker) = armedWithOtherDetail()
        hikeRepository.commitRoute(hike)
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val gate = CompletableDeferred<Unit>()
        hikeRepository.nextPersistGate = gate
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(hikeRepository.nextPersistGate).isNull()
        controller.callback()
        gate.complete(Unit)
        runCurrent()
        return controller
    }

    private suspend fun TestScope.deliverAfterSelection(
        select: DefaultTrailWalkController.() -> Unit
    ): DefaultTrailWalkController {
        val (controller, tracker) = createArmedTracker()
        val gate = CompletableDeferred<Unit>()
        hikeRepository.nextHikeReadGate = gate
        val delivery = async { tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3])) }
        runCurrent()
        assertThat(hikeRepository.nextHikeReadGate).isNull()
        controller.select()
        runCurrent()
        gate.complete(Unit)
        delivery.await()
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(hikeRepository.openWalk(hike.id)).isNull()
        return controller
    }
}
