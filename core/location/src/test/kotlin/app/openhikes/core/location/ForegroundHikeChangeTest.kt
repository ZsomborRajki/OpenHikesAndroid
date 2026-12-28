package app.openhikes.core.location

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForegroundHikeChangeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val hike = PausedWalkFixture(clock).hike
    private val profile = RouteProfile.from(hike.route)
    private val library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))

    @Test
    fun aRestoredLineNeedsFreshArrivalEvidenceEvenWhenTheDeletionIsLate() = inDetail { app, busy ->
        app.walk.detachForegroundHike(hike.id)
        app.walk.onAppBackgrounded()
        runCurrent()
        assertThat(app.walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        for (index in 0..2) emitPoint(app, index)
        library.replaceHikes(emptyList())
        busy.isHolding = true
        app.walk.onHikeDeleted(hike.id)
        busy.isHolding = false
        library.restoreHike(hike)
        emitPoint(app, 3)
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
        assertThat(app.walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        busy.release()
        runCurrent()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isTrue()
        for (index in 0..3) emitPoint(app, index)
        assertThat(library.openWalk(hike.id)).isNotNull()
    }

    @Test
    fun aCheckpointReplyAfterARestoreDoesNotAdoptTheRestoredGeneration() = inDetail { app, _ ->
        app.walk.restoreAtLaunch()
        val reply = CompletableDeferred<Unit>()
        library.walkReplies.add(reply)
        val start = async { app.walk.startByHand(hike.id) }
        runCurrent()
        assertThat(library.openWalk(hike.id)).isNotNull()
        library.replaceHikes(emptyList())
        app.walk.onHikeDeleted(hike.id)
        library.restoreHike(hike)
        reply.complete(Unit)
        start.await()
        runCurrent()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
    }

    @Test
    fun aRestoreKeepsItsOwnFollowChoiceButDoesNotInheritTheDeletedWalk() = inDetail { app, busy ->
        assertThat(app.walk.setAutoFollowEnabled(hike.id, false)).isTrue()
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        library.replaceHikes(emptyList())
        busy.isHolding = true
        app.walk.onHikeDeleted(hike.id)
        busy.isHolding = false
        val restored = hike.copy(customName = "Restored", autoFollowEnabled = true)
        library.restoreHike(restored)
        app.walk.attachForegroundHike(restored, profile)
        runCurrent()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)

        busy.release()
        runCurrent()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }

    @Test
    fun aDelayedDeletionKeepsTheRestoredTrailAndItsNewWalk() = inDetail { app, busy ->
        library.replaceHikes(emptyList())
        busy.isHolding = true
        app.walk.onHikeDeleted(hike.id)
        busy.isHolding = false
        val restored = hike.copy(customName = "Restored")
        library.restoreHike(restored)
        app.walk.attachForegroundHike(restored, profile)
        runCurrent()
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        val checkpoint = checkNotNull(library.openWalk(hike.id))

        busy.release()
        runCurrent()
        assertThat(library.openWalk(hike.id)).isEqualTo(checkpoint)
        assertThat(app.walk.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }

    @Test
    fun aDelayedCallbackKeepsDepartureEvidenceOnTheCommittedLine() = inDetail { app, _ ->
        library.commitRoute(hike)
        for (index in 0..2) emitPoint(app, index)
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        app.walk.onHikeRouteChanged(hike.id, hike.route)
        runCurrent()
        emitPoint(app, 3)
        assertThat(library.openWalk(hike.id)?.isAlong(hike.route)).isTrue()
    }

    @Test
    fun selectingAnotherTrailWithdrawsAnAutomaticDepartureDuringItsFirstWrite() = inDetail { app, _ ->
        val gate = CompletableDeferred<Unit>()
        library.nextPersistGate = gate
        for (index in 0..3) emitPoint(app, index)
        assertThat(library.nextPersistGate).isNull()
        app.walk.selectForegroundHike(HikeId("other"))
        gate.complete(Unit)
        runCurrent()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
    }

    @Test
    fun aSelectionDuringAManualStartDoesNotInterruptThatWalk() = inDetail { app, _ ->
        val gate = CompletableDeferred<Unit>()
        library.nextPersistGate = gate
        val start = async { app.walk.startByHand(hike.id) }
        runCurrent()
        assertThat(library.nextPersistGate).isNull()
        app.walk.selectForegroundHike(HikeId("other"))
        gate.complete(Unit)
        runCurrent()
        assertThat(start.await()).isTrue()
        assertThat(app.walk.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        assertThat(app.walk.pause()).isTrue()
    }

    @Test
    fun aFixOvertakingTheSelectionJobUsesTheQueuedSelection() = inDetail { app, busy ->
        for (index in 0..2) emitPoint(app, index)
        busy.isHolding = true
        app.walk.selectForegroundHike(HikeId("other"))
        busy.isHolding = false
        emitPoint(app, 3)
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(app.walk.progressState.value.followMarkerDistanceMeters).isNull()
        busy.release()
    }

    @Test
    fun aFailedVerificationRemainsUncertainAfterClosingUntilAnotherEdit() = inDetail { app, _ ->
        val edited = hike.copy(route = hike.route.reversed())
        app.walk.onHikeRouteChanged(hike.id, hike.route)
        library.nextHikeReadFailure = IOException("Storage unavailable")
        app.walk.attachForegroundHike(edited, RouteProfile.from(edited.route))
        runCurrent()
        app.walk.detachForegroundHike(hike.id)
        app.walk.onAppBackgrounded()
        runCurrent()
        assertThat(app.walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.NOT_STARTED)
        library.replaceHikes(listOf(edited))
        app.walk.onHikeRouteChanged(hike.id, edited.route)
        assertThat(app.walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.NOT_STARTED)
        assertThat(app.walk.confirmArrival(edited)).isEqualTo(TrailArrivalStart.CONFIRMING)
    }

    @Test
    fun updatingPhotosKeepsTheVisitMarkerAndActiveWalk() = inDetail { app, _ ->
        val controller = app.walk
        assertThat(controller.startByHand(hike.id)).isTrue()
        emitPoint(app, 0)
        assertThat(controller.progressState.value.followMarkerRouteRevision)
            .isEqualTo(TrailWalkRecord.routeRevision(hike.route))
        val marker = checkNotNull(controller.progressState.value.followMarkerDistanceMeters)
        val key = checkNotNull(controller.sessionState.value.activeWalkKey)
        val visit = checkNotNull(controller.openedTrail.value).visit

        val photo = HikePhoto(id = "summit", hikeId = hike.id, capturedAtEpochMillis = clock.now().toEpochMilli())
        controller.attachForegroundHike(hike.copy(photos = listOf(photo)), profile)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike?.photos).containsExactly(photo)
        assertThat(controller.openedTrail.value?.visit).isEqualTo(visit)
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isEqualTo(marker)
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
    }

    @Test
    fun startAfterAnEditUsesTheSavedLineBeforeTheDetailCanAttachItsNewProfile() = inDetail { app, busy ->
        val controller = app.walk
        // Editing leaves the detail attached. Start reaches the engine before the edit callback
        // runs there, and the detail is still waiting for its read and profile.
        val edited = hike.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(edited))
        busy.isHolding = true
        controller.onHikeRouteChanged(hike.id, edited.route)
        busy.isHolding = false
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(library.openWalk(hike.id)?.isAlong(edited.route)).isTrue()
        val key = checkNotNull(controller.sessionState.value.activeWalkKey)

        busy.release()
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        runCurrent()
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
        assertThat(library.savedWalks()).isEmpty()
    }

    @Test
    fun anEditDuringTheStartReadCannotActivateTheSupersededLine() = inDetail { app, _ ->
        val controller = app.walk
        val firstEdit = hike.copy(route = hike.route.reversed())
        library.replaceHikes(listOf(firstEdit))
        controller.onHikeRouteChanged(hike.id, firstEdit.route)
        runCurrent()

        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        val start = async { controller.startByHand(hike.id) }
        runCurrent()
        assertThat(library.nextHikeReadGate).isNull()
        assertThat(start.isCompleted).isFalse()
        val latest = hike.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(latest))
        controller.onHikeRouteChanged(hike.id, latest.route)
        gate.complete(Unit)
        runCurrent()

        assertThat(start.await()).isTrue()
        assertThat(library.openWalk(hike.id)?.isAlong(latest.route)).isTrue()
        assertThat(library.savedWalks()).isEmpty()
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
    }

    @Test
    fun anEditCommittedBeforeTheFirstCheckpointWithdrawsTheOldStart() = inDetail { app, _ ->
        val controller = app.walk
        val gate = CompletableDeferred<Unit>()
        library.nextPersistGate = gate
        val start = async { controller.startByHand(hike.id) }
        runCurrent()
        assertThat(library.nextPersistGate).isNull()
        val latest = hike.copy(route = hike.route.reversed())
        library.replaceHikes(listOf(latest))
        controller.onHikeRouteChanged(hike.id, latest.route)
        gate.complete(Unit)
        runCurrent()

        assertThat(start.await()).isFalse()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
        assertThat(library.savedWalks()).isEmpty()
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(library.openWalk(hike.id)?.isAlong(latest.route)).isTrue()
    }

    @Test
    fun aLatePhotoReadCannotRestoreTheOldLineBetweenEditAndStart() = inDetail { app, busy ->
        val controller = app.walk
        val photo = HikePhoto(id = "summit", hikeId = hike.id, capturedAtEpochMillis = clock.now().toEpochMilli())
        val old = hike.copy(photos = listOf(photo))
        val edited = old.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(edited))
        busy.isHolding = true
        controller.onHikeRouteChanged(hike.id, edited.route)
        // The metadata read was already in flight and its preparation finishes after the save.
        controller.attachForegroundHike(old, profile)
        busy.isHolding = false
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(library.openWalk(hike.id)?.isAlong(edited.route)).isTrue()
        val key = checkNotNull(controller.sessionState.value.activeWalkKey)

        busy.release()
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(edited)
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
    }

    @Test
    fun backAndLateAttachmentsCannotEndAWalkOnTheSecondEdit() = inDetail { app, _ ->
        val controller = app.walk
        val first = hike.copy(route = hike.route.dropLast(1))
        val second = first.copy(route = first.route.dropLast(1))
        val other = hike.copy(id = HikeId("other"))
        controller.onHikeRouteChanged(hike.id, first.route)
        controller.onHikeRouteChanged(hike.id, second.route)
        library.replaceHikes(listOf(second, other))
        runCurrent()
        assertThat(controller.startByHand(hike.id)).isTrue()
        val key = checkNotNull(controller.sessionState.value.activeWalkKey)
        controller.attachForegroundHike(first, RouteProfile.from(first.route))
        runCurrent()
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)

        controller.attachForegroundHike(second, RouteProfile.from(second.route))
        controller.detachForegroundHike(hike.id)
        controller.attachForegroundHike(other, profile)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(other)
        controller.detachForegroundHike(other.id)
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(second)
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
        controller.attachForegroundHike(second, RouteProfile.from(second.route))
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(second)
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
    }

    @Test
    fun backWithAnOldDetailRestoresTheSavedProfileAndAutoStart() = inDetail { app, _ ->
        val controller = app.walk
        val edited = hike.copy(route = hike.route.dropLast(1))
        val other = hike.copy(id = HikeId("other"))
        library.replaceHikes(listOf(edited, other))
        controller.onHikeRouteChanged(hike.id, edited.route)
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        controller.attachForegroundHike(other, profile)
        runCurrent()
        controller.detachForegroundHike(other.id)
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(edited)
        emitPoint(app, 0)
        assertThat(controller.progressState.value.followMarkerRouteRevision)
            .isEqualTo(TrailWalkRecord.routeRevision(edited.route))
        for (index in 1..3) emitPoint(app, index)
        val savedDistance = RouteProfile.from(edited.route).totalDistanceMeters
        assertThat(library.openWalk(hike.id)?.routeDistanceMeters).isEqualTo(savedDistance)
    }

    @Test
    fun returningDuringTheFirstReadPreservesItsTimedRetry() = inDetail(timed = true) { app, _ ->
        val controller = app.walk
        val edited = hike.copy(route = hike.route.reversed())
        library.replaceHikes(listOf(edited))
        controller.onHikeRouteChanged(hike.id, edited.route)
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(library.nextHikeReadGate).isNull()
        val reads = library.hikeReads
        controller.onAppBackgrounded()
        runCurrent()
        library.nextHikeReadFailure = IOException("Storage unavailable")
        controller.onAppForegrounded()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertThat(app.engine.locationFeed.activeProfile.value).isNull()
        advanceTimeBy(5_000L)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(edited)
        assertThat(library.hikeReads).isEqualTo(reads + 1)
    }

    @Test
    fun choosingAnotherTrailEndsArrivalBeforeTheNewLineCanBeVerified() = inDetail { app, _ ->
        val controller = app.walk
        val other = hike.copy(id = HikeId("other"))
        val edited = other.copy(route = other.route.reversed())
        library.replaceHikes(listOf(hike, edited))
        controller.onHikeRouteChanged(other.id, edited.route)
        controller.detachForegroundHike(hike.id)
        controller.onAppBackgrounded()
        runCurrent()
        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        controller.onAppForegrounded()
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        controller.attachForegroundHike(other, profile)
        runCurrent()
        try {
            assertThat(library.nextHikeReadGate).isNull()
            for (index in 0..3) emitPoint(app, index)
            assertThat(controller.sessionState.value.isWalkActive).isFalse()
            assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        } finally {
            gate.complete(Unit)
        }
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(edited)
    }

    @Test
    fun lateAdmissionOfAnEarlierArrivalCannotOvertakeTheVisitBeingVerified() = inDetail { app, _ ->
        val controller = app.walk
        val other = hike.copy(id = HikeId("other"))
        val edited = other.copy(route = other.route.reversed())
        library.replaceHikes(listOf(hike, edited))
        controller.onHikeRouteChanged(other.id, edited.route)
        controller.detachForegroundHike(hike.id)
        controller.onAppBackgrounded()
        runCurrent()
        // The arrival reader has taken a copy of the armed trail. Before it calls the
        // controller, the hiker opens another one whose stored line is still being checked.
        controller.onAppForegrounded()
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        controller.attachForegroundHike(other, profile)
        runCurrent()
        try {
            assertThat(library.nextHikeReadGate).isNull()
            assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.NOT_STARTED)
            for (index in 0..3) emitPoint(app, index)
            assertThat(controller.sessionState.value.isWalkActive).isFalse()
            assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        } finally {
            gate.complete(Unit)
        }
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(edited)
    }

    @Test
    fun aDelayedArrivalCannotStartAnEarlierLineOfTheSameVisibleTrail() = inDetail { app, _ ->
        val controller = app.walk
        val edited = hike.copy(route = hike.route.reversed())
        library.replaceHikes(listOf(edited))
        controller.onHikeRouteChanged(hike.id, edited.route)
        runCurrent()

        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.NOT_STARTED)
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        runCurrent()
        assertThat(controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.NOT_STARTED)
        assertThat(controller.confirmArrival(edited)).isEqualTo(TrailArrivalStart.CONFIRMING)
    }

    @Test
    fun verifyingAnotherTrailDoesNotBlockFixesOrPause() = inDetail { app, _ ->
        val controller = app.walk
        assertThat(controller.startByHand(hike.id)).isTrue()
        val other = hike.copy(id = HikeId("other"))
        val edited = other.copy(route = other.route.dropLast(1))
        library.replaceHikes(listOf(hike, edited))
        controller.onHikeRouteChanged(other.id, edited.route)
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        controller.attachForegroundHike(other, profile)
        runCurrent()
        try {
            assertThat(library.nextHikeReadGate).isNull()
            emitPoint(app, 1)
            val pause = async { controller.pause() }
            runCurrent()
            assertThat(pause.isCompleted).isTrue()
            assertThat(pause.await()).isTrue()
            assertThat(controller.progressState.value.lastMatchedDistanceMeters).isGreaterThan(0.0)
        } finally {
            gate.complete(Unit)
        }
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(edited)
    }

    @Test
    fun aHeldVerificationCannotUndoTheLineConfirmedByStart() = inDetail { app, _ ->
        val controller = app.walk
        controller.onHikeRouteChanged(hike.id, hike.route)
        val newer = hike.copy(route = hike.route.dropLast(1))
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        controller.attachForegroundHike(newer, RouteProfile.from(newer.route))
        runCurrent()
        try {
            assertThat(library.nextHikeReadGate).isNull()
            library.replaceHikes(listOf(newer))
            val start = async { controller.startByHand(hike.id) }
            runCurrent()
            assertThat(start.isCompleted).isTrue()
            assertThat(start.await()).isTrue()
        } finally {
            gate.complete(Unit)
        }
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(newer)
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(library.openWalk(hike.id)?.isAlong(newer.route)).isTrue()
    }

    @Test
    fun aNewerLineFromTheLibraryCanReplaceAnEditWithoutAnotherEditorCallback() = inDetail { app, _ ->
        val controller = app.walk
        val edited = hike.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(edited))
        controller.onHikeRouteChanged(hike.id, edited.route)
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        runCurrent()
        val replacement = hike.copy(route = hike.route.reversed())
        library.replaceHikes(listOf(replacement))
        controller.attachForegroundHike(replacement, RouteProfile.from(replacement.route))
        runCurrent()
        val opened = checkNotNull(controller.openedTrail.value)
        assertThat(opened.hike).isEqualTo(replacement)
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        runCurrent()
        assertThat(controller.openedTrail.value).isEqualTo(opened)
    }

    @Test
    fun aReplacementCanBeVerifiedWhenStorageRecoversUnlessItsDetailWasReleased() = inDetail(timed = true) { app, _ ->
        val controller = app.walk
        val edited = hike.copy(route = hike.route.dropLast(1))
        controller.onHikeRouteChanged(hike.id, edited.route)
        val other = hike.copy(id = HikeId("other"))
        controller.attachForegroundHike(other, profile)
        runCurrent()
        assertThat(app.engine.locationFeed.activeProfile.value).isNotNull()
        val replacement = hike.copy(route = hike.route.reversed())
        library.replaceHikes(listOf(replacement, other))
        library.nextHikeReadFailure = IOException("Storage unavailable")
        controller.attachForegroundHike(replacement, RouteProfile.from(replacement.route))
        runCurrent()
        assertThat(app.engine.locationFeed.activeProfile.value).isNull()
        assertThat(controller.openedTrail.value?.hike).isNotEqualTo(replacement)
        advanceTimeBy(5_000L)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(replacement)

        library.replaceHikes(listOf(edited))
        library.nextHikeReadFailure = IOException("Storage unavailable")
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        runCurrent()
        controller.detachForegroundHike(hike.id)
        runCurrent()
        val reads = library.hikeReads
        advanceTimeBy(5_000L)
        runCurrent()
        assertThat(library.hikeReads).isEqualTo(reads)
        assertThat(controller.openedTrail.value?.hike).isEqualTo(replacement)
    }

    @Test
    fun aLongOutageWaitsForForegroundAndDeletionCancelsThePendingRead() = inDetail(timed = true) { app, _ ->
        val controller = app.walk
        controller.onHikeRouteChanged(hike.id, hike.route.dropLast(1))
        val replacement = hike.copy(route = hike.route.reversed())
        library.replaceHikes(listOf(replacement))
        library.nextHikeReadFailure = IOException("Storage unavailable")
        controller.attachForegroundHike(replacement, RouteProfile.from(replacement.route))
        runCurrent()
        val initialReads = library.hikeReads
        library.nextHikeReadFailure = IOException("Still unavailable")
        advanceTimeBy(60_000L)
        runCurrent()
        assertThat(library.hikeReads).isEqualTo(initialReads + 1)
        controller.onAppBackgrounded()
        runCurrent()
        controller.onAppForegrounded()
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(replacement)

        library.nextHikeReadFailure = IOException("Storage unavailable again")
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        controller.onHikeDeleted(hike.id)
        runCurrent()
        val reads = library.hikeReads
        advanceTimeBy(60_000L)
        runCurrent()
        assertThat(library.hikeReads).isEqualTo(reads)
        assertThat(controller.openedTrail.value).isNull()
    }

    @Test
    fun elevationAndPhotoUpdatesOnAnEditedLineNeedNoAdditionalRead() = inDetail { app, _ ->
        val controller = app.walk
        val edited = hike.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(edited))
        controller.onHikeRouteChanged(hike.id, edited.route)
        val reads = library.hikeReads
        val elevated = edited.copy(route = edited.route.map { it.copy(elevationMeters = 200.0) })
        val photo = HikePhoto(id = "summit", hikeId = hike.id, capturedAtEpochMillis = clock.now().toEpochMilli())
        val elevatedProfile = RouteProfile.from(elevated.route)
        controller.attachForegroundHike(elevated, elevatedProfile)
        controller.attachForegroundHike(elevated.copy(photos = listOf(photo)), elevatedProfile)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike?.photos).containsExactly(photo)
        assertThat(library.hikeReads).isEqualTo(reads)
    }

    @Test
    fun aFailedCheckStopsTheOldLinesPreviewAndAutoStart() = inDetail { app, _ ->
        val controller = app.walk
        controller.onHikeRouteChanged(hike.id, hike.route)
        runCurrent()
        emitPoint(app, 0)
        emitPoint(app, 1)
        val newer = hike.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(newer))
        library.nextHikeReadFailure = IOException("Storage unavailable")
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        controller.attachForegroundHike(newer, RouteProfile.from(newer.route))
        runCurrent()
        try {
            emitPoint(app, 2)
            emitPoint(app, 3)
            assertThat(controller.sessionState.value.isWalkActive).isFalse()
            assertThat(app.engine.locationFeed.activeProfile.value).isNull()
        } finally {
            gate.complete(Unit)
        }
        runCurrent()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isNull()
        assertThat(app.engine.locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun startResolvesTheUncertainLineBeforeALateOldAttachment() = inDetail { app, _ ->
        val controller = app.walk
        controller.onHikeRouteChanged(hike.id, hike.route)
        val newer = hike.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(newer))
        library.nextHikeReadFailure = IOException("Storage unavailable")
        controller.attachForegroundHike(newer, RouteProfile.from(newer.route))
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        val start = async { controller.startByHand(hike.id) }
        runCurrent()
        assertThat(start.isCompleted).isFalse()
        controller.attachForegroundHike(hike, profile)
        gate.complete(Unit)
        runCurrent()
        assertThat(start.await()).isTrue()
        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(library.openWalk(hike.id)?.isAlong(newer.route)).isTrue()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(newer)
    }

    @Test
    fun aQueuedOldLineCannotCancelVerificationOrInheritDepartureEvidence() = inDetail { app, _ ->
        val controller = app.walk
        controller.onHikeRouteChanged(hike.id, hike.route)
        runCurrent()
        emitPoint(app, 0)
        emitPoint(app, 1)
        val newer = hike.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(newer))
        library.nextHikeReadFailure = IOException("Storage unavailable")
        controller.attachForegroundHike(newer, RouteProfile.from(newer.route))
        runCurrent()
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike).isEqualTo(newer)
        emitPoint(app, 2)
        emitPoint(app, 3)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isNotNull()
    }

    @Test
    fun anUnverifiedAttachmentDoesNotEndAnActiveWalk() = inDetail { app, _ ->
        val controller = app.walk
        controller.onHikeRouteChanged(hike.id, hike.route)
        runCurrent()
        assertThat(controller.startByHand(hike.id)).isTrue()
        val key = checkNotNull(controller.sessionState.value.activeWalkKey)
        val other = hike.copy(route = hike.route.reversed())
        library.nextHikeReadFailure = IOException("Storage unavailable")
        controller.attachForegroundHike(other, RouteProfile.from(other.route))
        runCurrent()
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
        assertThat(app.engine.locationFeed.activeProfile.value).isNotNull()
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
    }

    @Test
    fun aMissingLineCannotBeReattachedFromAnOldRead() = inDetail { app, _ ->
        val controller = app.walk
        controller.onHikeRouteChanged(hike.id, hike.route)
        library.replaceHikes(emptyList())
        val other = hike.copy(route = hike.route.reversed())
        controller.attachForegroundHike(other, RouteProfile.from(other.route))
        controller.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(controller.startByHand(hike.id)).isFalse()
        assertThat(app.engine.locationFeed.activeProfile.value).isNull()
    }

    private suspend fun TestScope.emitPoint(app: HikeReminderLaunch, index: Int) {
        val point = TestFixtures.TRAIL_POINTS[index]
        clock.advanceBy(Duration.ofSeconds(2))
        app.engine.locationFeed.emitFix(
            LocationFix(
                latitude = point.latitude,
                longitude = point.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 6.0,
                elevationMeters = 535.0,
                speedMps = 1.4
            )
        )
        runCurrent()
    }

    private fun inDetail(
        timed: Boolean = false,
        test: suspend TestScope.(HikeReminderLaunch, HoldingDispatcher) -> Unit
    ) = runTest {
        val standard = StandardTestDispatcher(testScheduler)
        val dispatcher = HoldingDispatcher(standard)
        val app = HikeReminderLaunch(if (timed) standard else dispatcher, tempFolder.newFolder(), clock, library)
        try {
            app.openShell()
            app.walk.attachForegroundHike(hike, profile)
            runCurrent()
            assertThat(app.walk.openedTrail.value?.hike).isEqualTo(hike)
            test(app, dispatcher)
        } finally {
            dispatcher.release()
            app.end()
        }
    }
}
