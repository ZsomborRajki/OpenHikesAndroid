package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailStopRecent
import app.openhikes.core.model.TrailWaypoint
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The save of a drawing and the clear after it are one write in the queue of the drawing's writes. */
@OptIn(ExperimentalCoroutinesApi::class)
class TrailDraftWriteCoordinatorTest {
    private val hike = Hike(id = HikeId("ridge"), title = "Ridge", distanceMeters = 1_000.0, dateEpochMillis = 0L)
    private val drafts = RecordingDrafts()

    @Test
    fun aSaveClearsTheDrawingBeforeAnyLaterWriteAndWhoeverWaitsSeesItDone() = runTest {
        val coordinator = coordinator()
        val writingHike = CompletableDeferred<Unit>()
        val save = coordinator.enqueueSave(drafts, draftOf("ridge")) {
            writingHike.await()
            Result.success(hike)
        }
        coordinator.enqueueWrite(drafts, draftOf("next"))
        var waited = false
        launch {
            coordinator.load(drafts)
            waited = true
        }
        runCurrent()
        assertThat(drafts.writes.map { it.waypoints.single().id }).containsExactly("ridge")
        assertThat(waited).isFalse()

        writingHike.complete(Unit)
        runCurrent()

        assertThat(save.await().getOrThrow()).isEqualTo(TrailDraftSave(hike.id, isDraftCleared = true))
        assertThat(drafts.writes).hasSize(3)
        assertThat(drafts.writes.drop(1)).containsExactly(StoredTrailDraft.Empty, draftOf("next")).inOrder()
        assertThat(waited).isTrue()
        assertThat(coordinator.savedStillStored).isNull()
    }

    @Test
    fun aRefusedSaveLeavesTheDrawingStored() = runTest {
        val coordinator = coordinator()

        val save = coordinator.enqueueSave(drafts, draftOf("ridge")) {
            Result.failure(IOException("Disk full"))
        }.await()

        assertThat(save.isFailure).isTrue()
        assertThat(drafts.writes.single().waypoints).isEqualTo(draftOf("ridge").waypoints)
        assertThat(coordinator.savedStillStored).isNull()
    }

    @Test
    fun theDrawingHoldsTheIdOfItsHikeBeforeTheHikeIsWritten() = runTest {
        var storedFirst: HikeId? = null

        val save = coordinator().enqueueSave(drafts, draftOf("ridge")) { hikeId ->
            storedFirst = drafts.writes.single().savedAs
            Result.success(hike.copy(id = hikeId))
        }.await()

        assertThat(storedFirst).isNotNull()
        assertThat(save.getOrThrow().hikeId).isEqualTo(storedFirst)
    }

    @Test
    fun aPhoneTooFullToStoreTheIdStillGetsItsHike() = runTest {
        val coordinator = coordinator()
        drafts.failure = IOException("Disk full")

        val save = coordinator.enqueueSave(drafts, draftOf("ridge")) { Result.success(hike) }.await()

        assertThat(save.getOrThrow()).isEqualTo(TrailDraftSave(hike.id, isDraftCleared = false))
        // The stored drawing knows of no hike, but this launch does.
        drafts.failure = null
        drafts.stored = draftOf("ridge")
        coordinator.load(drafts)
        assertThat(coordinator.savedStillStored).isEqualTo(hike.id)
    }

    @Test
    fun theHikeOfAStoredDrawingIsKnownAfterARestartAndStaysWithItUntilItIsCleared() = runTest {
        drafts.stored = draftOf("ridge").copy(savedAs = hike.id)
        val coordinator = coordinator()
        coordinator.load(drafts)
        assertThat(coordinator.savedStillStored).isEqualTo(hike.id)

        coordinator.writeAndAwait(drafts, draftOf("named"))
        assertThat(drafts.writes.single()).isEqualTo(draftOf("named").copy(savedAs = hike.id))
        coordinator.writeAndAwait(drafts, StoredTrailDraft.Empty)
        coordinator.writeAndAwait(drafts, draftOf("next"))

        assertThat(drafts.writes.last()).isEqualTo(draftOf("next"))
    }

    @Test
    fun aSavedDrawingThatCouldNotBeClearedIsRememberedUntilAClearSucceeds() = runTest {
        val coordinator = coordinator()
        drafts.failure = IOException("Disk full")

        val save = coordinator.enqueueSave(drafts, draftOf("ridge")) { Result.success(hike) }.await()

        assertThat(save.getOrThrow().isDraftCleared).isFalse()
        assertThat(coordinator.savedStillStored).isEqualTo(hike.id)
        coordinator.writeAndAwait(drafts, StoredTrailDraft.Empty)
        assertThat(coordinator.savedStillStored).isNotNull()

        drafts.failure = null
        coordinator.writeAndAwait(drafts, StoredTrailDraft.Empty)
        assertThat(coordinator.savedStillStored).isNull()
    }

    private fun TestScope.coordinator() = TrailDraftWriteCoordinator(backgroundScope)

    private fun draftOf(id: String) =
        StoredTrailDraft(waypoints = listOf(TrailWaypoint.at(GeoCoordinate(47.72, 12.83), id = id)))

    /** Every write that landed, in order; a clear is an empty draft. */
    private class RecordingDrafts : TrailDraftRepository {
        val writes = mutableListOf<StoredTrailDraft>()
        var failure: IOException? = null
        var stored: StoredTrailDraft? = null

        override val recentStops: Flow<List<TrailStopRecent>> = emptyFlow()

        override suspend fun loadDraft(): TrailDraftLoadResult =
            stored?.let(TrailDraftLoadResult::Loaded) ?: TrailDraftLoadResult.Empty

        override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> = write(draft)

        override suspend fun clearDraft(): Result<Unit> = write(StoredTrailDraft.Empty)

        override suspend fun recordRecentStop(recent: TrailStopRecent) = Unit

        override suspend fun removeRecentStop(id: String) = Unit

        private fun write(draft: StoredTrailDraft): Result<Unit> =
            failure?.let { Result.failure(it) } ?: Result.success(Unit).also { writes += draft }
    }
}
