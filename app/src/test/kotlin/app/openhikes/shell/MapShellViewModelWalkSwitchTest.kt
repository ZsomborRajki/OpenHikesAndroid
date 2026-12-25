package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.KeptRecordingWait
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.MapActivityCapsuleControls
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.testing.isShowingDialog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapShellViewModelWalkSwitchTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val trailA = HikeId("ridge-loop")
    private val trailB = HikeId("valley-loop")

    @Test
    fun endHikeAndRecordProceedsOnceForKeptAndDiscardedAndConsumesOnlyOwnedResult() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        walkController.startByHand(trailA)
        walkController.emitStartNotice(trailA, "Ridge Loop")
        val keptGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = keptGate
        shellVm.onRequestEndWalkForRecording()
        assertThat(shellVm.endWalkForRecordingPrompt.value.isAsking).isTrue()

        shellVm.onConfirmEndWalkForRecording()
        runCurrent()
        assertThat(shellVm.endWalkForRecordingPrompt.value.isShowingDialog).isFalse()
        keptGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(walkController.sessionState.value.lastEndedWalk).isNull()
        assertThat(recorder.startCount).isEqualTo(1)
        recorder.discard()

        // Short walk returning Discarded also ends and proceeds once.
        walkController.startByHand(trailB)
        walkController.nextEndResult = TrailWalkEnd.Discarded
        val discardedGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = discardedGate
        shellVm.onRequestEndWalkForRecording()
        shellVm.onConfirmEndWalkForRecording()
        runCurrent()
        discardedGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(recorder.startCount).isEqualTo(2)
    }

    @Test
    fun endHikeAndRecordGatedReplacementOnSameTrailAndOtherTrailLeavesNewWalkActive() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        // Replacement on the SAME trail while endWalk is suspended.
        walkController.startByHand(trailA)
        shellVm.onRequestEndWalkForRecording()
        val sameTrailGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = sameTrailGate
        shellVm.onConfirmEndWalkForRecording()
        runCurrent()

        walkController.endWalkGate = null
        walkController.endWalk()
        walkController.startByHand(trailA)
        val sameTrailReplacement = checkNotNull(walkController.sessionState.value.activeWalkKey)

        sameTrailGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(sameTrailReplacement)
        assertThat(shellVm.endWalkForRecordingPrompt.value.isRefused).isFalse()
        assertThat(recorder.startCount).isEqualTo(0)

        // Replacement on ANOTHER trail while endWalk is suspended.
        shellVm.onRequestEndWalkForRecording()
        val otherTrailGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = otherTrailGate
        shellVm.onConfirmEndWalkForRecording()
        runCurrent()

        walkController.endWalkGate = null
        walkController.endWalk()
        walkController.startByHand(trailB)
        val otherTrailReplacement = checkNotNull(walkController.sessionState.value.activeWalkKey)

        otherTrailGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(otherTrailReplacement)
        assertThat(shellVm.endWalkForRecordingPrompt.value.isRefused).isFalse()
        assertThat(recorder.startCount).isEqualTo(0)
    }

    @Test
    fun endHikeAndRecordDoubleConfirmationEndsOnceAndDisappearancePreservesUnrelatedResult() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        // Double confirmation while endWalk suspends.
        walkController.startByHand(trailA)
        shellVm.onRequestEndWalkForRecording()
        val doubleGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = doubleGate
        shellVm.onConfirmEndWalkForRecording()
        shellVm.onConfirmEndWalkForRecording()
        runCurrent()
        doubleGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.endCalls).isEqualTo(1)
        assertThat(recorder.startCount).isEqualTo(1)
        recorder.discard()

        // Walk disappears on its own (leaving lastEndedWalk) while switch confirmation is gated.
        walkController.startByHand(trailA)
        val endedBySelf = sampleWalk(trailA, "self-ended-a")
        shellVm.onRequestEndWalkForRecording()
        val vanishGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = vanishGate
        shellVm.onConfirmEndWalkForRecording()
        runCurrent()

        walkController.endWalkGate = null
        walkController.nextEndResult = TrailWalkEnd.Kept(endedBySelf)
        walkController.endWalk()
        vanishGate.complete(Unit)
        advanceUntilIdle()

        assertThat(recorder.startCount).isEqualTo(1)
        assertThat(walkController.sessionState.value.lastEndedWalk).isEqualTo(endedBySelf)
        assertThat(shellVm.endWalkForRecordingPrompt.value.isShowingDialog).isFalse()
    }

    @Test
    fun endHikeAndRecordWriteRefusalShowsRetryAndKeepFollowingAndRetriesSafely() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        walkController.startByHand(trailA)
        val walkAKey = checkNotNull(walkController.sessionState.value.activeWalkKey)
        walkController.nextEndResult = TrailWalkEnd.Refused
        val refusedGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = refusedGate

        shellVm.onRequestEndWalkForRecording()
        shellVm.onConfirmEndWalkForRecording()
        runCurrent()
        refusedGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(walkAKey)
        assertThat(recorder.startCount).isEqualTo(0)
        assertThat(shellVm.endWalkForRecordingPrompt.value.isRefused).isTrue()
        assertThat(shellVm.endWalkForRecordingPrompt.value.askedWalk).isEqualTo(walkAKey)

        // Keep Following dismisses the refusal while keeping the walk active.
        shellVm.onCancelEndWalkForRecording()
        advanceUntilIdle()
        assertThat(shellVm.endWalkForRecordingPrompt.value.isShowingDialog).isFalse()
        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(walkAKey)

        // Refuse again, then retry and succeed.
        walkController.nextEndResult = TrailWalkEnd.Refused
        shellVm.onRequestEndWalkForRecording()
        shellVm.onConfirmEndWalkForRecording()
        advanceUntilIdle()
        assertThat(shellVm.endWalkForRecordingPrompt.value.isRefused).isTrue()

        val retryGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = retryGate
        shellVm.onConfirmEndWalkForRecording()
        runCurrent()
        retryGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(shellVm.endWalkForRecordingPrompt.value.isShowingDialog).isFalse()
        assertThat(recorder.startCount).isEqualTo(1)
    }

    @Test
    fun recordInsteadProceedsOnceForKeptAndDiscardedAndConsumesOnlyOwnedResult() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        walkController.startByHand(trailA)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        val keptGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = keptGate
        advanceUntilIdle()
        assertThat(shellVm.offTrailQuestion.value).isNotNull()

        shellVm.onRecordInsteadFromOffTrail()
        runCurrent()
        assertThat(shellVm.offTrailQuestion.value).isNull()
        keptGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(walkController.sessionState.value.lastEndedWalk).isNull()
        assertThat(recorder.startCount).isEqualTo(1)
        recorder.discard()

        // Short walk returning Discarded also switches cleanly once.
        walkController.startByHand(trailB)
        walkController.emitOffTrailQuestion(trailB, "Valley Loop")
        walkController.nextEndResult = TrailWalkEnd.Discarded
        val discardedGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = discardedGate
        advanceUntilIdle()

        shellVm.onRecordInsteadFromOffTrail()
        runCurrent()
        discardedGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(recorder.startCount).isEqualTo(2)
    }

    @Test
    fun recordInsteadGatedReplacementOnSameTrailAndOtherTrailLeavesNewWalkActive() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        // Replacement on the SAME trail (with its own off-trail question) while gated.
        walkController.startByHand(trailA)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        val sameTrailGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = sameTrailGate
        advanceUntilIdle()

        shellVm.onRecordInsteadFromOffTrail()
        runCurrent()

        walkController.endWalkGate = null
        walkController.endWalk()
        walkController.startByHand(trailA)
        val sameTrailReplacement = checkNotNull(walkController.sessionState.value.activeWalkKey)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        advanceUntilIdle()

        sameTrailGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(sameTrailReplacement)
        assertThat(shellVm.offTrailQuestion.value?.walkKey).isEqualTo(sameTrailReplacement)
        assertThat(shellVm.offTrailQuestion.value?.handOffFailed).isFalse()
        assertThat(recorder.startCount).isEqualTo(0)

        // Replacement on ANOTHER trail while gated.
        val otherTrailGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = otherTrailGate
        shellVm.onRecordInsteadFromOffTrail()
        runCurrent()

        walkController.endWalkGate = null
        walkController.endWalk()
        walkController.startByHand(trailB)
        val otherTrailReplacement = checkNotNull(walkController.sessionState.value.activeWalkKey)

        otherTrailGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(otherTrailReplacement)
        assertThat(shellVm.offTrailQuestion.value).isNull()
        assertThat(recorder.startCount).isEqualTo(0)
    }

    @Test
    fun recordInsteadDoubleConfirmationEndsOnceAndDisappearancePreservesUnrelatedResult() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        walkController.startByHand(trailA)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        val doubleGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = doubleGate
        advanceUntilIdle()

        shellVm.onRecordInsteadFromOffTrail()
        shellVm.onRecordInsteadFromOffTrail()
        runCurrent()
        doubleGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.endCalls).isEqualTo(1)
        assertThat(recorder.startCount).isEqualTo(1)
        recorder.discard()

        // Walk A replaced by Walk B which ends and leaves lastEndedWalk while A's handoff is gated.
        walkController.startByHand(trailA)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        val vanishGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = vanishGate
        advanceUntilIdle()

        shellVm.onRecordInsteadFromOffTrail()
        runCurrent()

        walkController.endWalkGate = null
        walkController.endWalk()
        walkController.startByHand(trailB)
        val unrelatedResult = sampleWalk(trailB, "unrelated-walk-b")
        walkController.nextEndResult = TrailWalkEnd.Kept(unrelatedResult)
        walkController.endWalk()

        vanishGate.complete(Unit)
        advanceUntilIdle()

        assertThat(recorder.startCount).isEqualTo(1)
        assertThat(walkController.sessionState.value.lastEndedWalk).isEqualTo(unrelatedResult)
        assertThat(shellVm.offTrailQuestion.value).isNull()
    }

    @Test
    fun recordInsteadWriteRefusalShowsRetryAndKeepFollowingAndRetriesSafely() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        walkController.startByHand(trailA)
        val walkAKey = checkNotNull(walkController.sessionState.value.activeWalkKey)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        walkController.nextEndResult = TrailWalkEnd.Refused
        val refusedGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = refusedGate
        advanceUntilIdle()

        shellVm.onRecordInsteadFromOffTrail()
        runCurrent()
        refusedGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(walkAKey)
        assertThat(recorder.startCount).isEqualTo(0)
        assertThat(shellVm.offTrailQuestion.value?.handOffFailed).isTrue()
        assertThat(shellVm.offTrailQuestion.value?.walkKey).isEqualTo(walkAKey)

        // Retry with storage writable succeeds once.
        val retryGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = retryGate
        shellVm.onRecordInsteadFromOffTrail()
        runCurrent()
        retryGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(shellVm.offTrailQuestion.value).isNull()
        assertThat(recorder.startCount).isEqualTo(1)
        recorder.discard()

        // Refusal followed by Keep Following leaves walk active and clears both prompts.
        walkController.startByHand(trailB)
        val walkBKey = checkNotNull(walkController.sessionState.value.activeWalkKey)
        walkController.emitOffTrailQuestion(trailB, "Valley Loop")
        walkController.nextEndResult = TrailWalkEnd.Refused
        advanceUntilIdle()

        shellVm.onRecordInsteadFromOffTrail()
        advanceUntilIdle()
        assertThat(shellVm.offTrailQuestion.value?.handOffFailed).isTrue()

        shellVm.onKeepFollowingOffTrail()
        advanceUntilIdle()
        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(walkBKey)
        assertThat(walkController.sessionState.value.offTrailQuestion).isNull()
        assertThat(shellVm.offTrailQuestion.value).isNull()
        assertThat(recorder.startCount).isEqualTo(1)
    }

    @Test
    fun preConfirmWalkReplacementAndStaleExpectedKeysRejectSwitchOnBothEntryPoints() = runTest {
        val walkController = FakeTrailWalkController()
        val recorder = FakeRecordingController()
        val shellVm = createViewModel(walkController, recorder)

        walkController.startByHand(trailA)
        val walkAKey = checkNotNull(walkController.sessionState.value.activeWalkKey)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        shellVm.onRequestEndWalkForRecording()
        advanceUntilIdle()

        // Replace on the same trail before either confirmation arrives.
        walkController.endWalk()
        walkController.startByHand(trailA)
        val walkBKey = checkNotNull(walkController.sessionState.value.activeWalkKey)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        advanceUntilIdle()

        shellVm.onConfirmEndWalkForRecording(expectedWalk = walkAKey)
        shellVm.onRecordInsteadFromOffTrail(expectedWalk = walkAKey)
        shellVm.onKeepFollowingOffTrail(expectedWalk = walkAKey)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(walkBKey)
        assertThat(shellVm.offTrailQuestion.value?.walkKey).isEqualTo(walkBKey)
        assertThat(recorder.startCount).isEqualTo(0)
    }

    @Test
    fun recordInsteadStartsWithTheWalksSeedAndEndHikeAndRecordCarriesNone() = runTest {
        val walkController = FakeTrailWalkController()
        val recordingController = FakeRecordingController()
        val shellVm = createViewModel(walkController, recordingController)
        val seed = RecordingSeed(
            startedAtEpochMillis = 1_000L,
            points = listOf(
                RecordingPoint(47.0, 12.0, 1_000L, 10.0, flags = RecordingPointFlags.CARRIED),
                RecordingPoint(47.001, 12.0, 60_000L, 10.0, flags = RecordingPointFlags.CARRIED)
            )
        )
        walkController.nextHandOffSeed = seed

        walkController.startByHand(trailA)
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        advanceUntilIdle()
        shellVm.onRecordInsteadFromOffTrail()
        advanceUntilIdle()

        val request = checkNotNull(shellVm.proceedToRecordingRequest.value)
        assertThat(walkController.handOffCalls).isEqualTo(1)
        assertThat(recordingController.startSeeds).containsExactly(seed)
        shellVm.onConsumeProceedToRecordingRequest(request.token)
        assertThat(shellVm.proceedToRecordingRequest.value).isNull()

        // End Hike and Record ends the walk into History and starts a recording of its own.
        recordingController.discard()
        walkController.startByHand(trailB)
        shellVm.onRequestEndWalkForRecording()
        shellVm.onConfirmEndWalkForRecording()
        advanceUntilIdle()
        assertThat(recordingController.startSeeds).containsExactly(seed, null).inOrder()
        assertThat(walkController.handOffCalls).isEqualTo(1)
    }

    @Test
    fun aKeptHikeOpensTheRecordingScreenWithoutEndingTheWalkFromEitherEntryPoint() = runTest {
        val walkController = FakeTrailWalkController()
        val recordingController = FakeRecordingController()
        recordingController.setSessionState(
            RecordingSessionState(
                keptRecording = KeptRecording(sessionId = "kept", waitsFor = KeptRecordingWait.SAVE_RETRY)
            )
        )
        val shellVm = createViewModel(walkController, recordingController)
        walkController.startByHand(trailA)
        val walkKey = checkNotNull(walkController.sessionState.value.activeWalkKey)

        // The map's Record: no question about ending the walk, only the recording screen and its card.
        shellVm.onRequestEndWalkForRecording()
        advanceUntilIdle()
        assertThat(shellVm.endWalkForRecordingPrompt.value.isAsking).isFalse()
        val request = checkNotNull(shellVm.proceedToRecordingRequest.value)
        assertThat(recordingController.startCount).isEqualTo(0)
        shellVm.onConsumeProceedToRecordingRequest(request.token)

        // A question asked before the hike was kept is answered the same way.
        shellVm.onConfirmEndWalkForRecording(expectedWalk = walkKey)
        advanceUntilIdle()
        val kept = checkNotNull(shellVm.proceedToRecordingRequest.value)
        shellVm.onConsumeProceedToRecordingRequest(kept.token)

        // Record Instead hands nothing over and leaves the walk going.
        walkController.nextHandOffSeed = RecordingSeed(startedAtEpochMillis = 1_000L, points = emptyList())
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        advanceUntilIdle()
        shellVm.onRecordInsteadFromOffTrail()
        advanceUntilIdle()
        assertThat(shellVm.proceedToRecordingRequest.value).isNotNull()
        assertThat(recordingController.startCount).isEqualTo(0)

        assertThat(walkController.handOffCalls).isEqualTo(0)
        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(walkKey)
        assertThat(walkController.sessionState.value.isWalkActive).isTrue()
    }

    @Test
    fun askingToRecordOrToStopIsNewerThanAPlaceStillBeingLookedUp() = runTest {
        val walkController = FakeTrailWalkController()
        val shellVm = createViewModel(walkController)
        walkController.startByHand(trailA)
        val walk = MapActivity.Walk(trailA)

        val beforeRecord = shellVm.mapFocusGate.claim(underWay = walk)
        shellVm.onRequestEndWalkForRecording()
        assertThat(shellVm.endWalkForRecordingPrompt.value.isAsking).isTrue()
        assertThat(shellVm.mapFocusGate.holds(beforeRecord, underWay = walk)).isFalse()

        val beforeStop = shellVm.mapFocusGate.claim(underWay = walk)
        shellVm.createActivityChrome(walkController.sessionState.value).onStop(
            MapActivityCapsuleControls(
                activity = walk,
                offersStop = true,
                pause = null,
                walkKey = walkController.sessionState.value.activeWalkKey
            )
        )
        assertThat(shellVm.capsuleWalkPrompt.value.isAskingEnd).isTrue()
        assertThat(shellVm.mapFocusGate.holds(beforeStop, underWay = walk)).isFalse()
    }

    private fun sampleWalk(hikeId: HikeId, walkId: String): HikeWalk = HikeWalk(
        id = walkId,
        hikeId = hikeId,
        startedAtEpochMillis = 10_000L,
        endedAtEpochMillis = 70_000L,
        distanceMeters = 500.0,
        durationSeconds = 60.0,
        coveredIntervals = listOf(0.0, 500.0),
        furthestDistanceMeters = 500.0,
        routeDistanceMeters = 1_000.0,
        endReason = TrailWalkEndReason.ENDED
    )

    private fun createViewModel(
        walkController: FakeTrailWalkController,
        recordingController: FakeRecordingController = FakeRecordingController()
    ): MapShellViewModel = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = FakeHikeRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        recordingController = recordingController,
        trailWalkController = walkController,
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt()
    )
}
