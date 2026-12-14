package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.model.StoredTrailDraft
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async

/**
 * Serializes device-local Trail Maker draft writes on [applicationScope] so writes survive
 * navigation pops and a reopened editor always awaits pending writes from the previous session
 * before reading the stored draft.
 *
 * Each write hands back the repository's result. Writes made while drawing are not awaited, and a
 * failure there stays quiet because the drawing is still on screen. Leaving the editor awaits its
 * own write with [writeAndAwait], so a refusal keeps Trail Maker open.
 */
@Singleton
class TrailDraftWriteCoordinator @Inject constructor(@ApplicationScope private val applicationScope: CoroutineScope) {
    private val lock = Any()
    private var latestWriteJob: Job? = null

    fun enqueueWrite(repository: TrailDraftRepository, snapshot: StoredTrailDraft): Deferred<Result<Unit>> =
        synchronized(lock) {
            val previous = latestWriteJob
            val write = applicationScope.async {
                previous?.join()
                if (snapshot.isEmpty) {
                    repository.clearDraft()
                } else {
                    repository.saveDraft(snapshot)
                }
            }
            latestWriteJob = write
            write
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
