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

/**
 * Seam reading what other hikers published, read-only and with no account: the hikes a reviewer
 * listed, and the photos a reviewer added to a trail, curated or published.
 *
 * [isConfigured] is false in a build that cannot ask (it carries no read-only token, or nowhere
 * to send a report to), and then nothing is ever asked and every answer is empty. Each method asks
 * only when called, so nothing is fetched before the hiker opens Community trails or a trail in it.
 * A hiker in [hiddenAuthorIds] is blocked on this device: their hikes and photos are dropped
 * before a page's limit is spent, so blocking someone costs the list nothing.
 */
interface PublishedHikeSource {
    val isConfigured: Boolean

    suspend fun listings(area: CommunitySearchArea, limit: Int, hiddenAuthorIds: Set<String>): PublishedListingsAnswer

    /**
     * The published hike behind [listing], with its photos downloaded into
     * [stagingDirectoryPath]: or [PublishedHikeAnswer.Gone] when the listing is no longer
     * published, which is checked on the server, not taken from the list.
     */
    suspend fun hike(listing: CommunityListing, stagingDirectoryPath: String): PublishedHikeAnswer

    /** Photos other hikers added to the trail [listingId] names, downloaded into [stagingDirectoryPath]. */
    suspend fun contributedPhotos(
        listingId: String,
        hiddenAuthorIds: Set<String>,
        stagingDirectoryPath: String
    ): ContributedPhotosAnswer
}
