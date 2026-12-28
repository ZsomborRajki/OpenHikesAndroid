package app.openhikes.core.testing.android

import app.openhikes.core.data.HikeLinkFailure
import app.openhikes.core.data.HikeLinkRepository
import app.openhikes.core.data.HikeLinkShare
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** A [HikeLinkRepository] that answers what a test seeded, and waits for [gate] while it is set. */
class FakeHikeLinkRepository : HikeLinkRepository {
    private val shared = MutableStateFlow<Set<HikeId>>(emptySet())

    var nextShare: HikeLinkShare = HikeLinkShare.Shared("https://openhikes.app/$LINK_ID", "Thumsee Loop")
    var nextStop: HikeLinkFailure? = null

    /** Completed by the test to let a waiting share or stop answer. */
    var gate: CompletableDeferred<Unit>? = null

    /** Every hike asked to be shared, in order. */
    val shareRequests = mutableListOf<HikeId>()

    /** Every hike whose links were asked to stop, in order. */
    val stopRequests = mutableListOf<HikeId>()

    fun setHasLinks(hikeId: HikeId, hasLinks: Boolean) {
        shared.update { if (hasLinks) it + hikeId else it - hikeId }
    }

    override fun observeHasLinks(hikeId: HikeId): Flow<Boolean> = shared.map { hikeId in it }

    override suspend fun share(hikeId: HikeId, placeName: (TrailPoint) -> String): HikeLinkShare {
        shareRequests += hikeId
        gate?.await()
        return nextShare.also { if (it is HikeLinkShare.Shared) setHasLinks(hikeId, true) }
    }

    override suspend fun stop(hikeId: HikeId): HikeLinkFailure? {
        stopRequests += hikeId
        gate?.await()
        return nextStop.also { if (it == null) setHasLinks(hikeId, false) }
    }

    override fun onHikeDeleted(hikeId: HikeId): Job {
        setHasLinks(hikeId, false)
        return Job().apply { complete() }
    }

    override val pendingStops = MutableStateFlow(false)

    override fun retryPendingStops(): Job = Job().apply {
        if (nextStop == null) pendingStops.value = false
        complete()
    }

    companion object {
        const val LINK_ID = "ebNqj4YnC5iVeK4bgJgUgA"
    }
}
