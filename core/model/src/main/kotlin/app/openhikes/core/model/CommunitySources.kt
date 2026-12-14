package app.openhikes.core.model

import java.io.IOException

/**
 * Incremental arrival updates emitted while Wikimedia Commons thumbnails download along a curated
 * trail preview so tiles and map pins appear in walking order as they land.
 */
sealed interface CommonsRouteProgress {
    data class Picked(val count: Int) : CommonsRouteProgress

    data class Landed(val photo: CommonsTrailPhoto) : CommonsRouteProgress
}

/**
 * Seam supplying curated OpenStreetMap `route=hiking` trails from offline countries, pre-built
 * trail cells, and Overpass fallback.
 */
interface CuratedTrailSource {
    suspend fun trails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome

    suspend fun trail(relationId: Long): CuratedTrail?

    suspend fun trailsMatching(query: String, area: CommunitySearchArea? = null, limit: Int): CuratedTrailTitleAnswer

    suspend fun cachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> = emptyList()
}

/**
 * Why a route's question to Wikimedia Commons has no answer, as opposed to an answer of none:
 * nothing was found and a stretch's geosearch or a shortlisted file's details went unanswered
 * (offline, Data Saver, busy, refused, garbled, or unreachable), or every photo picked failed to
 * arrive. A curated preview treats both alike; a hike's first open must not, because an answer of
 * none is kept and never asked again. See [HikeCommonsPhotos].
 */
class CommonsRouteUnansweredException : IOException("Wikimedia Commons could not be asked about the whole route")

/**
 * Seam supplying openly licensed Wikimedia Commons photographs along a route or within a map area.
 */
interface CommonsPhotoSource {
    /**
     * Photos along [route], downloaded into [stagingDirectoryPath], in walking order. An empty list
     * is an answer only when Commons was asked about the whole route: otherwise this throws
     * [CommonsRouteUnansweredException].
     */
    suspend fun photosAlongRoute(route: List<RouteCoordinate>, stagingDirectoryPath: String): List<CommonsTrailPhoto>

    suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String,
        onProgress: suspend (CommonsRouteProgress) -> Unit
    ): List<CommonsTrailPhoto> = photosAlongRoute(route, stagingDirectoryPath)

    suspend fun photosInArea(area: CommunitySearchArea, stagingDirectoryPath: String): List<CommonsTrailPhoto>

    suspend fun downloadPhoto(photo: CommonsTrailPhoto, stagingDirectoryPath: String): CommonsTrailPhoto? = null
}
