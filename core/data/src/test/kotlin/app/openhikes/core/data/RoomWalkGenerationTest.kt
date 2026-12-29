package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomWalkGenerationTest : RoomDriveFixture() {
    @Test
    fun aFollowWriteDispatchedBeforeDeletionCannotChangeTheRestoredRow() = runTest {
        val device = phone()
        device.seed()
        val repo = createTestLibrary(
            device.db.portable,
            device.db.local,
            TestClock(),
            StandardTestDispatcher(testScheduler),
            device.routeCommits
        )
        val id = HikeId(trail.id)
        val restored = trail.toRestoredRows(emptyMap()).hike.autoFollowEnabled
        val release = CompletableDeferred<Unit>()
        queueDeletionAndRestore(device, id, release)
        val write = async(start = CoroutineStart.UNDISPATCHED) { repo.setAutoFollowEnabled(id, !restored) }
        release.complete(Unit)
        assertThat(write.await().isFailure).isTrue()
        assertThat(repo.observeHike(id).first()?.autoFollowEnabled).isEqualTo(restored)
        repo.setAutoFollowEnabled(id, !restored).getOrThrow()
        assertThat(repo.observeHike(id).first()?.autoFollowEnabled).isEqualTo(!restored)
    }

    @Test
    fun queuedWritesAndRetriesCannotReachTheRestoredHike() = runTest {
        val device = phone()
        device.seed()
        val repo = createTestLibrary(
            device.db.portable,
            device.db.local,
            TestClock(),
            StandardTestDispatcher(testScheduler),
            device.routeCommits
        )
        val id = HikeId(trail.id)
        val rows = trail.toRestoredRows(emptyMap())
        val generation = checkNotNull(repo.hikeGeneration(id))
        val old = TrailWalkRecord(
            hikeId = id.value,
            startedAtEpochMillis = 100L,
            routeDistanceMeters = 400.0,
            routeRevision = TrailWalkRecord.routeRevision(rows.route),
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(320.0)
        )
        repo.saveWalkInProgress(id, old) { true }.getOrThrow()
        val release = CompletableDeferred<Unit>()
        queueDeletionAndRestore(device, id, release)
        val milestone = async(start = CoroutineStart.UNDISPATCHED) { repo.updateWalkInProgress(old, generation) }
        val ending = async(start = CoroutineStart.UNDISPATCHED) {
            repo.finishWalk(old, 500L, TrailWalkEndReason.ENDED, generation)
        }
        release.complete(Unit)
        assertThat(milestone.await().isFailure).isTrue()
        assertThat(ending.await().getOrThrow()).isNull()
        assertThat(repo.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(repo.observeWalks(id).first()).isEmpty()

        val current = checkNotNull(repo.hikeGeneration(id))
        val fresh = old.copy(startedAtEpochMillis = 900L)
        repo.saveWalkInProgress(id, fresh) { true }.getOrThrow()
        assertThat(repo.updateWalkInProgress(old, generation).isFailure).isTrue()
        assertThat(repo.finishWalk(old, 500L, TrailWalkEndReason.ENDED, generation).getOrThrow()).isNull()
        assertThat(repo.getOpenWalksInProgress().getOrThrow()).containsExactly(fresh)
        assertThat(repo.observeWalks(id).first()).isEmpty()

        // Editing changes the line but leaves the walk's generation intact.
        device.routeCommits.write(id, route = { rows.route.take(2) }) { Unit }
        repo.updateWalkInProgress(fresh, current).getOrThrow()
        val kept = repo.finishWalk(fresh, 1000L, TrailWalkEndReason.ROUTE_CHANGED, current).getOrThrow()
        assertThat(kept?.id).isEqualTo(fresh.durableWalkId)
        assertThat(repo.getOpenWalksInProgress().getOrThrow()).isEmpty()
    }

    private fun CoroutineScope.queueDeletionAndRestore(device: Phone, id: HikeId, release: CompletableDeferred<Unit>) {
        val rows = trail.toRestoredRows(emptyMap())
        launch(start = CoroutineStart.UNDISPATCHED) {
            device.routeCommits.write(
                id,
                removed = { true },
                afterRemoval = { device.local.clearWalkInProgress(id.value) }
            ) {
                release.await()
                device.hikes.deleteHikeById(id.value)
            }
        }
        launch(start = CoroutineStart.UNDISPATCHED) {
            device.routeCommits.insertRoute(device.db.portable, id, rows.route) {
                device.hikes.insertHikeWithRoute(rows.hike, rows.routeChunks)
                true
            }
        }
    }
}
