package app.openhikes.core.model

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
 * Seam supplying openly licensed Wikimedia Commons photographs along a route or within a map area.
 */
interface CommonsPhotoSource {
    suspend fun photosAlongRoute(route: List<RouteCoordinate>, stagingDirectoryPath: String): List<CommonsTrailPhoto>

    suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String,
        onProgress: suspend (CommonsRouteProgress) -> Unit
    ): List<CommonsTrailPhoto> = photosAlongRoute(route, stagingDirectoryPath)

    suspend fun photosInArea(area: CommunitySearchArea, stagingDirectoryPath: String): List<CommonsTrailPhoto>

    suspend fun downloadPhoto(photo: CommonsTrailPhoto, stagingDirectoryPath: String): CommonsTrailPhoto? = null
}
