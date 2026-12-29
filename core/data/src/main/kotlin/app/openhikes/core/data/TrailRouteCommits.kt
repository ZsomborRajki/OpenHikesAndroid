package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkRecord
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A portable route write and its handoff to the walk engine. The device database, the editor
 * and Drive can all be busy after the write. Their callbacks need not arrive in commit order.
 *
 * An absent entry means no write seen this process. A committed deletion (null revision)
 * vetoes every line until the same ID is inserted again. The common writer lock spans the
 * portable transaction and publication. Delete the local row before letting an import reuse
 * its ID. No writer waits for the walk controller or for a location fix.
 */
@Singleton
internal class TrailRouteCommits @Inject constructor() {
    private class CommittedRoute(val revision: String?, val generation: Long) {
        fun rejects(candidate: String?): Boolean = revision == null || (candidate != null && candidate != revision)
    }

    private val writers = Mutex()
    private val latest = ConcurrentHashMap<HikeId, CommittedRoute>()

    @Volatile
    private var writing: HikeId? = null

    suspend fun <T> write(
        id: HikeId,
        route: (T) -> List<RouteCoordinate>? = { null },
        removed: (T) -> Boolean = { false },
        afterRemoval: suspend () -> Unit = {},
        transaction: suspend () -> T
    ): T = writers.withLock {
        currentCoroutineContext().ensureActive()
        // Room can commit before resuming the caller. Once admitted, finish receiving that
        // result and publishing its revision even if the editor or sync is cancelled meanwhile.
        withContext(NonCancellable) {
            writing = id
            try {
                // Pass the original transaction failure back across the coroutine boundary.
                runCatching { transaction() }.onSuccess { result ->
                    val generation = generationForWrite(id)
                    if (removed(result)) {
                        latest[id] = CommittedRoute(null, generation + 1)
                        afterRemoval()
                    } else {
                        route(result)?.let {
                            latest[id] = CommittedRoute(TrailWalkRecord.routeRevision(it), generation)
                        }
                    }
                }
            } finally {
                writing = null
            }
        }.getOrThrow()
    }

    private fun generationForWrite(id: HikeId): Long = latest[id]?.generation ?: 0L

    /** Capture the generation under the writer lock. An acknowledged retry publishes no line. */
    suspend fun <T> writeRecording(
        id: HikeId,
        route: (T) -> List<RouteCoordinate>?,
        transaction: suspend (Long) -> T
    ): T = write(id, route = route) { transaction(generationForWrite(id)) }

    /**
     * Room can deliver a restored row before the writer resumes to publish its generation.
     * Only a non-null row for an ID still marked deleted needs to wait for that handoff.
     */
    suspend fun awaitRestorePublication(id: HikeId) {
        if (writing == id && generation(id) == null) writers.withLock { Unit }
    }

    /** A committed ending and its checkpoint cleanup must both precede a delete or both see it. */
    suspend fun <T> withWalkGeneration(
        id: HikeId,
        expected: Long?,
        stale: () -> Result<T>,
        store: suspend () -> Result<T>
    ): Result<T> = writers.withLock {
        if (expected == null || generation(id) != expected) stale() else store()
    }

    fun matches(id: HikeId, revision: String): Boolean = latest[id]?.revision == revision

    fun superseded(id: HikeId, revision: String): Boolean = latest[id]?.rejects(revision) == true

    /** The local checkpoint's last veto, including the gap between a commit and its callback. */
    fun mayStart(id: HikeId, revision: String?): Boolean = writing != id && latest[id]?.rejects(revision) != true

    fun generation(id: HikeId): Long? {
        val current = latest[id] ?: return 0L
        return current.generation.takeIf { current.revision != null }
    }
}

/** Imports with a caller-supplied ID may refill a deleted slot. A skipped duplicate leaves it alone. */
internal suspend fun TrailRouteCommits.insertRoute(
    database: OpenHikesDatabase,
    id: HikeId,
    line: List<RouteCoordinate>,
    transaction: suspend () -> Boolean
): Boolean = write(id, route = { inserted -> if (inserted) line else null }) {
    database.withTransaction(transaction)
}
