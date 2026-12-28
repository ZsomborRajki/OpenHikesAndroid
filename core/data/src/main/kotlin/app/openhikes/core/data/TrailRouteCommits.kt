package app.openhikes.core.data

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
 * Only a line's revision stays here, for the current process. The common writer lock spans the
 * portable transaction and publication, never the later repairs or a walk's location fixes.
 */
@Singleton
internal class TrailRouteCommits @Inject constructor() {
    private val writers = Mutex()
    private val latest = ConcurrentHashMap<HikeId, String>()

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
                if (removed(result)) latest.remove(id)
                route(result)?.let { latest[id] = TrailWalkRecord.routeRevision(it) }
            }
        } finally {
            writing = null
        }
    }

    fun superseded(id: HikeId, revision: String): Boolean = latest[id]?.let { it != revision } == true

    /** The local checkpoint's last veto, including the gap between a commit and its callback. */
    fun mayStart(id: HikeId, revision: String?): Boolean =
        writing != id && (revision == null || !superseded(id, revision))
}
