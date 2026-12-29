package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveRecordingTest : RoomDriveFixture() {
    @Test
    fun incomingHikeWaitsForBothTheInitialClaimAndThePortableDraft() = runTest {
        val first = phone()
        val second = phone()
        first.seed()
        first.sync()
        val rows = trail.toRestoredRows(emptyMap())
        second.local.upsert(rows.localState.copy(ownsRecordingDraft = true))
        second.expectRetry()
        assertThat(second.hikes.getHikeById(trail.id)).isNull()

        second.hikes.insertHike(rows.hike.copy(isRecording = true))
        second.expectRetry()
        assertThat(second.hikes.getRecordingHikeIds()).containsExactly(trail.id)
    }

    @Test
    fun finishedRecordingSyncsAfterLocalWriteFailureButStillProtectsAWalk() = runTest {
        val first = phone()
        val second = phone()
        val repo = createTestLibrary(
            first.db.portable,
            first.db.local,
            TestClock(),
            StandardTestDispatcher(testScheduler),
            first.routeCommits
        )
        val id = HikeId(trail.id)
        val prepared = PreparedRecording(
            route = trail.route.map(ArchivedRoutePoint::toRouteCoordinate),
            distanceMeters = 400.0,
            routeLengthMeters = 400.0,
            recordedSeconds = 6.0,
            elevationGainMeters = 10.0,
            elevationLossMeters = 0.0,
            startedAtEpochMillis = 1000L
        )
        repo.createOrClaimRecordingDraft(id, 1000L, "Recording").getOrThrow()
        val device = first.db.local.openHelper.writableDatabase
        device.execSQL(
            "CREATE TRIGGER stop_clear BEFORE UPDATE OF owns_recording_draft ON hike_local_state " +
                "BEGIN SELECT RAISE(ABORT, 'Device cache write rejected'); END"
        )
        repo.finalizeRecordingDraft(id, "Recorded", null, 1000L, 7000L, prepared).getOrThrow()
        device.execSQL("DROP TRIGGER stop_clear")
        val stale = checkNotNull(first.local.getByHikeId(trail.id))
        assertThat(stale.ownsRecordingDraft).isTrue()
        assertThat(stale.climbMeters).isNull()
        first.sync()
        second.sync()
        assertThat(remote().hike?.walks).hasSize(1)

        second.hikes.updateCustomName(trail.id, "From phone B")
        second.sync()
        first.sync()
        assertThat(first.read()?.customName).isEqualTo("From phone B")

        second.hikes.deleteHikeById(trail.id)
        second.sync()
        first.local.upsertWalkInProgress(trail.id, "checkpoint")
        first.expectRetry()
        assertThat(first.hikes.getHikeById(trail.id)).isNotNull()
        first.local.clearWalkInProgress(trail.id)
        first.sync()
        assertThat(first.hikes.getHikeById(trail.id)).isNull()
        assertThat(first.local.getByHikeId(trail.id)).isNull()
    }
}
