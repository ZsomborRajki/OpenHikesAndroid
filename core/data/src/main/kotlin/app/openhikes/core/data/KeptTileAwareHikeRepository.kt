package app.openhikes.core.data

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * [HealthConnectAwareHikeRepository], with the map tiles kept around a hike let go of when it no
 * longer needs them. [DurableLibraryHikeRepository] wraps it.
 *
 * A deleted hike lets go of every tile it kept. An edited or reverted line lets go of the tiles
 * that no longer lie near it, as its corridor moved with it. Either way a tile another hike also
 * keeps stays. Letting go happens after the change landed, never before, and a failure to let go
 * does not undo the change: the tiles stay until the hike is deleted or the hiker deletes them.
 * Once the change landed, letting go runs to the end even if the caller is cancelled meanwhile (the
 * hiker leaving the screen that saved it): nothing at a later launch would let go of what a deleted
 * hike or a moved line left, nor of what their map's allowance noted it refused them.
 *
 * A recording draft lets go only when the library really deleted it: the library answers success
 * for a hike it does not hold and for one that is no longer a draft, and neither has lost anything.
 *
 * On a launch whose library could not be opened ([LibraryStorage]) nothing is let go of: the hikes
 * there are the temporary stand-in's, and a deletion in it says nothing about the hikes on disk,
 * whose tiles wait for a launch that can open them.
 */
@Singleton
internal class KeptTileAwareHikeRepository(
    private val library: HikeRepository,
    private val keptTiles: KeptTileStore,
    private val libraryStorage: LibraryStorage
) : HikeRepository by library {
    @Inject
    constructor(
        library: HealthConnectAwareHikeRepository,
        keptTiles: KeptTileStore,
        libraryStorage: LibraryStorage
    ) : this(library as HikeRepository, keptTiles, libraryStorage)

    override suspend fun deleteHike(hikeId: HikeId): Result<Unit> {
        val deleted = library.deleteHike(hikeId)
        if (deleted.isSuccess) letGo { if (libraryStorage.isDurable()) keptTiles.releaseHike(hikeId) }
        return deleted
    }

    override suspend fun deleteRecordingDraft(hikeId: HikeId): Result<Unit> {
        val wasDraft = libraryStorage.isDurable() && isRecordingDraft(hikeId)
        val deleted = library.deleteRecordingDraft(hikeId)
        if (deleted.isSuccess && wasDraft) letGo { if (isGone(hikeId)) keptTiles.releaseHike(hikeId) }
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
            letGo {
                if (libraryStorage.isDurable()) {
                    keptTiles.releaseOutside(hikeId, KeptTileCorridor.around(outcome.route))
                }
            }
        }
    }

    /** Runs [release], after a change that landed, to its end whether or not the caller is cancelled. */
    private suspend fun letGo(release: suspend () -> Unit) {
        withContext(NonCancellable) { release() }
    }

    /** Whether the library holds [hikeId] as a recording draft; `false` when it cannot tell. */
    private suspend fun isRecordingDraft(hikeId: HikeId): Boolean = try {
        library.observeHike(hikeId).first()?.isRecording == true
    } catch (_: IOException) {
        false
    }

    /** Whether the library positively no longer holds [hikeId]; `false` when it cannot tell. */
    private suspend fun isGone(hikeId: HikeId): Boolean = try {
        library.observeHike(hikeId).first() == null
    } catch (_: IOException) {
        false
    }
}
