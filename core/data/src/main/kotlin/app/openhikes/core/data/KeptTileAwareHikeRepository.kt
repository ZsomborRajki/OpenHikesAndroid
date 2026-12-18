package app.openhikes.core.data

import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The [HikeRepository] every screen and service uses: [HealthConnectAwareHikeRepository], with the
 * map tiles kept around a hike let go of when it no longer needs them.
 *
 * A deleted hike lets go of every tile it kept. An edited or reverted line lets go of the tiles
 * that no longer lie near it, as its corridor moved with it. Either way a tile another hike also
 * keeps stays. Letting go happens after the change landed, never before, and a failure to let go
 * does not undo the change: the tiles stay until the hike is deleted or the hiker deletes them.
 */
@Singleton
internal class KeptTileAwareHikeRepository(private val library: HikeRepository, private val keptTiles: KeptTileStore) :
    HikeRepository by library {
    @Inject
    constructor(
        library: HealthConnectAwareHikeRepository,
        keptTiles: KeptTileStore
    ) : this(library as HikeRepository, keptTiles)

    override suspend fun deleteHike(hikeId: HikeId): Result<Unit> {
        val deleted = library.deleteHike(hikeId)
        if (deleted.isSuccess) keptTiles.releaseHike(hikeId)
        return deleted
    }

    override suspend fun deleteRecordingDraft(hikeId: HikeId): Result<Unit> {
        val deleted = library.deleteRecordingDraft(hikeId)
        if (deleted.isSuccess) keptTiles.releaseHike(hikeId)
        return deleted
    }

    override suspend fun applyRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        edited: EditedLine
    ): RouteEditOutcome = library.applyRouteEdit(hikeId, expectedCurrentRoute, edited).also { outcome ->
        releaseOutsideTheNewLine(hikeId, outcome)
    }

    override suspend fun revertRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>
    ): RouteEditOutcome = library.revertRouteEdit(hikeId, expectedCurrentRoute).also { outcome ->
        releaseOutsideTheNewLine(hikeId, outcome)
    }

    private suspend fun releaseOutsideTheNewLine(hikeId: HikeId, outcome: RouteEditOutcome) {
        if (outcome is RouteEditOutcome.Saved) {
            keptTiles.releaseOutside(hikeId, KeptTileCorridor.around(outcome.route))
        }
    }
}
