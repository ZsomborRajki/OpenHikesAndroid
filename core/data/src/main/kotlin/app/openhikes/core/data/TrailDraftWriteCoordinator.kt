package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async

/** A hike saved from [drawing], which is still stored because storage refused to clear it. */
data class SavedTrailDrawing(val hikeId: HikeId, val drawing: StoredTrailDraft)

/** What [TrailDraftWriteCoordinator.enqueueSave] left: the saved hike, and whether its drawing is gone. */
data class TrailDraftSave(val hikeId: HikeId, val isDraftCleared: Boolean)

/**
 * Serializes device-local Trail Maker draft writes on [applicationScope] so writes survive
 * navigation pops and a reopened editor always awaits pending writes from the previous session
 * before reading the stored draft.
 *
 * Each write hands back the repository's result. Writes made while drawing are not awaited, and a
 * failure there stays quiet because the drawing is still on screen. Leaving the editor awaits its
 * own write with [writeAndAwait], so a refusal keeps Trail Maker open.
 *
 * Saving the drawing as a hike is one of those writes too ([enqueueSave]). Android can end the
 * screen in the middle of one, and the hike and the drawing it was made from must not part then: a
 * drawing left stored would be saved as a second hike, and one cleared late would take what a
 * reopened editor has drawn since.
 */
@Singleton
class TrailDraftWriteCoordinator @Inject constructor(@ApplicationScope private val applicationScope: CoroutineScope) {
    private val lock = Any()
    private var latestWriteJob: Job? = null

    /**
     * The hike last saved from a drawing that could not be cleared, until a clear succeeds, so an
     * editor that opens on that drawing finishes the clear instead of saving a second hike.
     */
    @Volatile
    var savedStillStored: SavedTrailDrawing? = null
        private set

    fun enqueueWrite(repository: TrailDraftRepository, snapshot: StoredTrailDraft): Deferred<Result<Unit>> = enqueue {
        if (snapshot.isEmpty) clear(repository) else repository.saveDraft(snapshot)
    }

    /**
     * Saves [drawing] as a hike with [save] and clears the stored draft once that has succeeded.
     * Both run to their end whatever becomes of the editor that asked, and one opened meanwhile
     * waits for them in [awaitPendingWrites].
     */
    fun enqueueSave(
        repository: TrailDraftRepository,
        drawing: StoredTrailDraft,
        save: suspend () -> Result<Hike>
    ): Deferred<Result<TrailDraftSave>> = enqueue {
        save().map { hike ->
            savedStillStored = SavedTrailDrawing(hike.id, drawing)
            TrailDraftSave(hike.id, isDraftCleared = clear(repository).isSuccess)
        }
    }

    private suspend fun clear(repository: TrailDraftRepository): Result<Unit> =
        repository.clearDraft().onSuccess { savedStillStored = null }

    private fun <T> enqueue(write: suspend () -> T): Deferred<T> = synchronized(lock) {
        val previous = latestWriteJob
        applicationScope.async {
            previous?.join()
            write()
        }.also { latestWriteJob = it }
    }

    suspend fun writeAndAwait(repository: TrailDraftRepository, snapshot: StoredTrailDraft): Result<Unit> =
        enqueueWrite(repository, snapshot).await()

    suspend fun awaitPendingWrites() {
        while (true) {
            val pending = synchronized(lock) { latestWriteJob } ?: return
            if (pending.isCompleted) return
            pending.join()
        }
    }
}
