package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkRecord
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A portable route write and its handoff to the walk engine. The device database, the editor
 * and Drive can all be busy after the write. Their callbacks need not arrive in commit order.
 *
 * An absent entry means no write seen this process. A committed deletion (null revision)
 * vetoes every line until the same ID is inserted again. The common writer lock spans the
 * portable transaction and publication, never the later repairs or a walk's location fixes.
 */
@Singleton
internal class TrailRouteCommits @Inject constructor() {
    private class CommittedRoute(val revision: String?) {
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
        transaction: suspend () -> T
    ): T = writers.withLock {
        writing = id
        try {
            transaction().also { result ->
                if (removed(result)) {
                    latest[id] = CommittedRoute(null)
                } else {
                    route(result)?.let { latest[id] = CommittedRoute(TrailWalkRecord.routeRevision(it)) }
                }
            }
        } finally {
            writing = null
        }
    }

    fun superseded(id: HikeId, revision: String): Boolean = latest[id]?.rejects(revision) == true

    /** The local checkpoint's last veto, including the gap between a commit and its callback. */
    fun mayStart(id: HikeId, revision: String?): Boolean = writing != id && latest[id]?.rejects(revision) != true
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
