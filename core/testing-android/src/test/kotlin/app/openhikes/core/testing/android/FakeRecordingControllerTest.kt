package app.openhikes.core.testing.android

import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The rules of `DefaultRecordingController` that a screen's test leans on without saying so. */
class FakeRecordingControllerTest {
    private val recorder = FakeRecordingController()

    @Test
    fun aStartWithARecordingUnderWayChangesNothing() = runTest {
        recorder.start()
        recorder.emitTrace(RecordingTraceSnapshot(points = LINE))
        val underWay = recorder.state.value

        recorder.start()
        assertThat(recorder.state.value).isEqualTo(underWay)

        recorder.pause()
        val paused = recorder.state.value
        recorder.start()
        assertThat(recorder.state.value).isEqualTo(paused)
        assertThat(recorder.trace.value.points).isEqualTo(LINE)
    }

    @Test
    fun aRefusedStartIsOverOnceAnotherIsAskedFor() = runTest {
        recorder.onPermissionResult(grantedFine = false)
        val refused = recorder.state.value
        assertThat(refused.failure).isEqualTo(RecordingFailure.LocationDenied)
        assertThat(refused.sessionId).isNull()

        recorder.onPermissionResult(grantedFine = true)

        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
        assertThat(recorder.state.value.failure).isNull()
    }

    @Test
    fun aRecordingThatTakesAWalkOnHasItsLineAndStartAtOnce() = runTest {
        val points = LINE.mapIndexed { index, point ->
            RecordingPoint(
                latitude = point.coordinate.latitude,
                longitude = point.coordinate.longitude,
                timestampEpochMillis = WALK_STARTED_AT + index * 60_000L,
                horizontalAccuracyMeters = RecordingSeed.CARRIED_ACCURACY_METERS
            )
        }

        recorder.start(carrying = RecordingSeed(startedAtEpochMillis = WALK_STARTED_AT, points = points))

        val state = recorder.state.value
        assertThat(state.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(state.sessionStartedAtEpochMillis).isEqualTo(WALK_STARTED_AT)
        assertThat(recorder.trace.value.points.map(RouteCoordinate::coordinate))
            .isEqualTo(LINE.map(RouteCoordinate::coordinate))
        assertThat(recorder.stats.value.distanceMeters).isGreaterThan(0.0)
    }

    @Test
    fun aStopWithNothingToDrawFailsAndKeepsTheRecording() = runTest {
        recorder.start()
        // A count without a line is no line.
        recorder.emitStats(RecordingStatsSnapshot(pointCount = 12))
        val sessionId = recorder.state.value.sessionId
        assertThat(recorder.settledStopDecision()?.step).isEqualTo(RecordingStopStep.END_EMPTY)

        val stopped = recorder.stop()

        assertThat(stopped.isFailure).isTrue()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(recorder.state.value.failure).isEqualTo(RecordingFailure.TooShort)
        assertThat(recorder.state.value.sessionId).isEqualTo(sessionId)
        assertThat(recorder.discardCount).isEqualTo(0)

        recorder.dismissFailure()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
    }

    @Test
    fun onlyARecordingStillGoingCanBeStopped() = runTest {
        assertThat(recorder.stop().isFailure).isTrue()
        assertThat(recorder.state.value).isEqualTo(RecordingSessionState())

        recorder.start()
        recorder.emitTrace(RecordingTraceSnapshot(points = LINE))
        assertThat(recorder.stop().getOrThrow().route).isEqualTo(LINE)
        assertThat(recorder.stop().isFailure).isTrue()
        assertThat(recorder.stopCount).isEqualTo(1)
    }

    @Test
    fun onlyAFailedSaveIsTriedAgain() = runTest {
        recorder.start()
        recorder.emitTrace(RecordingTraceSnapshot(points = LINE))
        val underWay = recorder.state.value
        assertThat(recorder.retrySave().isFailure).isTrue()
        assertThat(recorder.state.value).isEqualTo(underWay)

        recorder.nextStopFailure = IOException("Disk full")
        assertThat(recorder.stop(customName = "Ridge").isFailure).isTrue()

        assertThat(recorder.retrySave().getOrThrow().customName).isEqualTo("Ridge")
    }

    @Test
    fun aFailedRecordingIsNeitherPausedNorResumed() = runTest {
        recorder.start()
        recorder.simulateFailure(RecordingFailure.Storage("Disk full"))
        val failed = recorder.state.value

        recorder.pause()
        assertThat(recorder.state.value).isEqualTo(failed)
        recorder.resume()
        assertThat(recorder.state.value).isEqualTo(failed)
    }

    private companion object {
        const val WALK_STARTED_AT = 1_781_500_000_000L
        val LINE = listOf(
            RouteCoordinate(latitude = 47.7100, longitude = 12.8000),
            RouteCoordinate(latitude = 47.7110, longitude = 12.8010),
            RouteCoordinate(latitude = 47.7120, longitude = 12.8020)
        )
    }
}
