package app.openhikes.shell

import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.MapActivityCapsuleControls
import app.openhikes.core.model.MapActivityCapsulePolicy
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * A recording saved from the name question the map's activity controls put up asks for the store's
 * rating prompt, and so does a walk their *End and Save Hike* kept
 * once it covered its trail. A failed save, a discard, and a walk ended partway ask nothing, and
 * neither does anything saved while a form is open, which may put up a question of the app's own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapActivityCapsuleReviewPromptTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val reviewPrompt = FakeAppReviewPrompt()

    @Test
    fun aRecordingSavedFromTheCapsulesNameQuestionAsksOnce() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this, reviewPrompt)
        startDrawableRecording(recorder)

        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()
        assertThat(reviewPrompt.asked).isEmpty() // asking for a name is not a finish
        coordinator.onRecordingSaveConfirmed()
        advanceUntilIdle()

        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.RECORDING_NAMED)
    }

    @Test
    fun aFailedSaveAndADiscardAskNothing() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this, reviewPrompt)
        startDrawableRecording(recorder)

        recorder.nextStopFailure = IOException("Disk full")
        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()
        coordinator.onRecordingSaveConfirmed()
        advanceUntilIdle()
        assertThat(recorder.state.value.canRetrySave).isTrue()
        recorder.retrySave()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)

        startDrawableRecording(recorder)
        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()
        coordinator.onRecordingDiscardFromNameDialog()
        coordinator.onRecordingDiscardConfirmed()
        advanceUntilIdle()

        assertThat(recorder.discardCount).isEqualTo(1)
        assertThat(reviewPrompt.asked).isEmpty()
    }

    @Test
    fun endAndSaveHikeAsksOnlyOnceTheWalkCoveredItsTrail() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(FakeRecordingController(), walkController, this, reviewPrompt)
        val trailId = HikeId("ridge-loop")

        walkController.startByHand(trailId)
        walkController.nextEndResult = TrailWalkEnd.Kept(walk(trailId, covering = 500.0, of = 1_000.0))
        coordinator.onStopRequested(walkControls(walkController))
        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()
        assertThat(reviewPrompt.asked).isEmpty()

        walkController.startByHand(trailId)
        walkController.nextEndResult = TrailWalkEnd.Kept(walk(trailId, covering = 960.0, of = 1_000.0))
        coordinator.onStopRequested(walkControls(walkController))
        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()

        assertThat(coordinator.endingEvent.value).isNotNull()
        assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.TRAIL_FINISHED)
    }

    @Test
    fun nothingIsAskedWhileAFormIsOpenEvenACoveredOneAndNothingIsMadeUpForOnceItCloses() = runTest {
        val recorder = FakeRecordingController()
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(recorder, walkController, this, reviewPrompt)
        val trailId = HikeId("ridge-loop")
        val addPlace = AddHikePlaceRoute(trailId, 47.7, 12.8)

        coordinator.onScreensShown(listOf(MapHomeRoute, HikeDetailRoute(trailId), addPlace))
        endFinishedWalk(coordinator, walkController, trailId)
        assertThat(coordinator.endingEvent.value).isNotNull()
        coordinator.onScreensShown(listOf(MapHomeRoute, RecordingRoute, addPlace, MapModesRoute))
        saveRecording(coordinator, recorder)
        coordinator.onScreensShown(listOf(MapHomeRoute, HikeDetailRoute(trailId)))
        advanceUntilIdle()
        assertThat(reviewPrompt.asked).isEmpty()

        endFinishedWalk(coordinator, walkController, trailId)
        saveRecording(coordinator, recorder)
        assertThat(reviewPrompt.asked)
            .containsExactly(AppReviewMoment.TRAIL_FINISHED, AppReviewMoment.RECORDING_NAMED)
            .inOrder()
    }

    private suspend fun TestScope.endFinishedWalk(
        coordinator: MapActivityCapsuleCoordinator,
        walkController: FakeTrailWalkController,
        trailId: HikeId
    ) {
        walkController.startByHand(trailId)
        walkController.nextEndResult = TrailWalkEnd.Kept(walk(trailId, covering = 960.0, of = 1_000.0))
        coordinator.onStopRequested(walkControls(walkController))
        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()
    }

    private suspend fun TestScope.saveRecording(
        coordinator: MapActivityCapsuleCoordinator,
        recorder: FakeRecordingController
    ) {
        startDrawableRecording(recorder)
        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()
        coordinator.onRecordingSaveConfirmed()
        advanceUntilIdle()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    private fun walk(trailId: HikeId, covering: Double, of: Double) = HikeWalk(
        id = "walk-$covering",
        hikeId = trailId,
        startedAtEpochMillis = 0L,
        endedAtEpochMillis = 3_600_000L,
        distanceMeters = covering,
        durationSeconds = 3_000.0,
        coveredIntervals = listOf(0.0, covering),
        furthestDistanceMeters = covering,
        routeDistanceMeters = of,
        endReason = TrailWalkEndReason.ENDED
    )

    private fun recordingControls(recorder: FakeRecordingController): MapActivityCapsuleControls {
        val session = recorder.state.value
        return checkNotNull(
            MapActivityCapsulePolicy.resolveControls(
                recordingActive = session.isActive,
                recordingOnTop = false,
                recordingPhase = session.phase,
                recordingStoppable = session.isStoppable,
                recordingHasSession = session.sessionStartedAtEpochMillis != null,
                walkedHikeId = null,
                walkPhase = null,
                hikeOnTop = null,
                recordingSessionId = session.sessionId
            )
        )
    }

    private fun walkControls(walkController: FakeTrailWalkController): MapActivityCapsuleControls {
        val walk = walkController.sessionState.value
        return checkNotNull(
            MapActivityCapsulePolicy.resolveControls(
                recordingActive = false,
                recordingOnTop = false,
                recordingPhase = RecordingPhase.IDLE,
                recordingStoppable = false,
                recordingHasSession = false,
                walkedHikeId = walk.walkedHikeId,
                walkPhase = walk.phase,
                hikeOnTop = null,
                walkStartedAtEpochMillis = walk.walkStartedAtEpochMillis
            )
        )
    }

    private suspend fun startDrawableRecording(recorder: FakeRecordingController) {
        recorder.start()
        val id = HikeId(checkNotNull(recorder.state.value.sessionId))
        recorder.emitStats(RecordingStatsSnapshot(distanceMeters = 180.0, pointCount = 2))
        recorder.emitTrace(
            RecordingTraceSnapshot(
                hikeId = id,
                points = listOf(
                    RouteCoordinate(latitude = 47.71842, longitude = 12.83177),
                    RouteCoordinate(latitude = 47.71920, longitude = 12.83090)
                )
            )
        )
    }
}
