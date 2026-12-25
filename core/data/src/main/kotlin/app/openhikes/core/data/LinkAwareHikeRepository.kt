package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [KeptTileAwareHikeRepository], with the links a hike was shared by stopped once the hike is
 * deleted. [DurableLibraryHikeRepository] wraps it.
 *
 * They are stopped after the deletion landed, never before, and the deletion does not wait for
 * the site: a link that could not be stopped now is stopped at a later return to the foreground
 * ([HikeLinkRepository]). A recording draft was never shared.
 */
@Singleton
internal class LinkAwareHikeRepository(private val library: HikeRepository, private val links: HikeLinkRepository) :
    HikeRepository by library {
    @Inject
    constructor(library: KeptTileAwareHikeRepository, links: HikeLinkRepository) :
        this(library as HikeRepository, links)

    override suspend fun deleteHike(hikeId: HikeId): Result<Unit> {
        val deleted = library.deleteHike(hikeId)
        if (deleted.isSuccess) links.onHikeDeleted(hikeId)
        return deleted
    }
}
