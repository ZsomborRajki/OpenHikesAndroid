package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async

/** What [TrailDraftWriteCoordinator.enqueueSave] left: the saved hike, and whether its drawing is gone. */
data class TrailDraftSave(val hikeId: HikeId, val isDraftCleared: Boolean)

/**
 * Serializes device-local Trail Maker draft writes on [applicationScope] so writes survive
 * navigation pops and a reopened editor always awaits pending writes from the previous session
 * before reading the stored draft.
 *
 * Trail Maker awaits each draft write and holds Back if the drawing could not be stored.
 * Leaving the editor also waits for [writeAndAwait], so a refusal keeps Trail Maker open.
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
     * editor that opens on that drawing can finish the clear instead of saving a second hike. Every
     * write of the drawing keeps it as [StoredTrailDraft.savedAs], where [load] finds it once the app
     * was closed. Only a hint: the hike may never have been written, or be gone, and the drawing
     * changed since, which the editor checks first.
     */
    @Volatile
    var savedStillStored: HikeId? = null
        private set

    fun enqueueWrite(repository: TrailDraftRepository, snapshot: StoredTrailDraft): Deferred<Result<Unit>> = enqueue {
        if (snapshot.isEmpty) clear(repository) else repository.saveDraft(snapshot.copy(savedAs = savedStillStored))
    }

    /**
     * Saves [drawing] as a hike with [save], under the id that is given, and clears the stored draft
     * once that has succeeded. Both run to their end whatever becomes of the editor that asked, and
     * one opened meanwhile waits for them in [load].
     *
     * The id is stored with the drawing first, because a phone too full to clear the drawing is too
     * full to store it afterwards. One too full already still gets its hike: a second one later is
     * the smaller loss.
     */
    fun enqueueSave(
        repository: TrailDraftRepository,
        drawing: StoredTrailDraft,
        save: suspend (HikeId) -> Result<Hike>
    ): Deferred<Result<TrailDraftSave>> = enqueue {
        val hikeId = HikeId(UUID.randomUUID().toString())
        repository.saveDraft(drawing.copy(savedAs = hikeId))
        save(hikeId).map { hike ->
            savedStillStored = hike.id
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

    /** Reads the stored drawing once every write before it is done, and which hike it was saved as. */
    suspend fun load(repository: TrailDraftRepository): TrailDraftLoadResult {
        awaitPendingWrites()
        val result = repository.loadDraft()
        // What this launch knows is newer: the phone may have been too full to store it.
        if (result is TrailDraftLoadResult.Loaded && savedStillStored == null) savedStillStored = result.draft.savedAs
        return result
    }

    suspend fun awaitPendingWrites() {
        while (true) {
            val pending = synchronized(lock) { latestWriteJob } ?: return
            if (pending.isCompleted) return
            pending.join()
        }
    }
}
