package app.openhikes.core.model

import java.io.IOException

/**
 * Incremental arrival updates delivered serially while Wikimedia Commons thumbnails download.
 * [Picked] reports all photos about to be tried, in walking order and not downloaded yet, so a
 * search cut short still tells which were on their way. [Landed] reports each successfully staged
 * one of them in completion order; one that fails is not reported.
 */
sealed interface CommonsRouteProgress {
    data class Picked(val photos: List<CommonsTrailPhoto>) : CommonsRouteProgress

    data class Landed(val photo: CommonsTrailPhoto) : CommonsRouteProgress
}

/**
 * Seam supplying curated OpenStreetMap `route=hiking` trails from offline countries, pre-built
 * trail cells, and Overpass fallback.
 */
interface CuratedTrailSource {
    suspend fun trails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome

    suspend fun trail(relationId: Long): CuratedTrailLookup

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
     * Photos along [route], downloaded into [stagingDirectoryPath], in walking order. The directory
     * is created as needed. An empty list is an answer only when Commons was asked about the whole
     * route: otherwise this throws [CommonsRouteUnansweredException].
     */
    suspend fun photosAlongRoute(route: List<RouteCoordinate>, stagingDirectoryPath: String): List<CommonsTrailPhoto>

    /** Like [photosAlongRoute], optionally reporting [CommonsRouteProgress] during downloads. */
    suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String,
        onProgress: suspend (CommonsRouteProgress) -> Unit
    ): List<CommonsTrailPhoto> = photosAlongRoute(route, stagingDirectoryPath)

    suspend fun photosInArea(area: CommunitySearchArea, stagingDirectoryPath: String): List<CommonsTrailPhoto>

    /**
     * Whether this launch asks Commons about map areas at all. An automated test never reaches
     * Wikimedia: it asks only when it names a seeded scenario.
     */
    val searchesAreas: Boolean
        get() = true

    /**
     * Photos in [area] for a search the hiker asked for, downloaded into [stagingDirectoryPath], or
     * why Commons could not be asked: offline or under Data Saver, busy, or unreachable. An answer
     * of none is [CommonsAreaPhotoAnswer.Photos] with no photos.
     */
    suspend fun areaPhotos(area: CommunitySearchArea, stagingDirectoryPath: String): CommonsAreaPhotoAnswer =
        CommonsAreaPhotoAnswer.Photos(photosInArea(area, stagingDirectoryPath))

    suspend fun downloadPhoto(photo: CommonsTrailPhoto, stagingDirectoryPath: String): CommonsTrailPhoto? = null
}

/**
 * What Wikimedia Commons said about a map area a hiker asked about: its photos, possibly none, or
 * why it could not be asked, which is not an answer of none.
 */
sealed interface CommonsAreaPhotoAnswer {
    data class Photos(val photos: List<CommonsTrailPhoto>) : CommonsAreaPhotoAnswer

    data class Unanswered(val outage: PlaceSearchOutage) : CommonsAreaPhotoAnswer
}
