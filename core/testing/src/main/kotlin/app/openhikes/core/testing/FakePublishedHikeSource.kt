package app.openhikes.core.testing

import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityOrigin
import app.openhikes.core.model.CommunityPublication
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.ContributedPhotosAnswer
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PublishedHikeAnswer
import app.openhikes.core.model.PublishedHikeContents
import app.openhikes.core.model.PublishedHikeOutage
import app.openhikes.core.model.PublishedHikeSource
import app.openhikes.core.model.PublishedListingsAnswer
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.SharedPhotoAuthor
import java.io.File

/**
 * Deterministic in-memory [PublishedHikeSource] seeded with hikes other hikers published, for unit
 * and ViewModel tests. It records every question, so a test can prove one was never asked.
 *
 * [listingsOutage], [hikeOutage] and [contributionsOutage] answer as the live source does when the
 * database is offline, throttling or refusing; a listing id in [goneListingIds] answers as a hike
 * taken down since the list was fetched.
 */
class FakePublishedHikeSource(
    var listings: List<CommunityListing> = PublishedHikeFixtures.listings(),
    var contentsById: Map<String, PublishedHikeContents> = PublishedHikeFixtures.contents(),
    var contributionsByListingId: Map<String, List<CommonsTrailPhoto>> = emptyMap(),
    override var isConfigured: Boolean = true
) : PublishedHikeSource {
    var listingsOutage: PublishedHikeOutage? = null
    var hikeOutage: PublishedHikeOutage? = null
    var contributionsOutage: PublishedHikeOutage? = null
    var goneListingIds: Set<String> = emptySet()

    val listingRequests = mutableListOf<ListingRequest>()
    val hikeRequests = mutableListOf<String>()
    val contributionRequests = mutableListOf<String>()

    /** Runs before [listings] answers; a test can suspend here to hold a search mid-flight. */
    var beforeListingsAnswer: suspend (CommunitySearchArea) -> Unit = {}

    override suspend fun listings(
        area: CommunitySearchArea,
        limit: Int,
        hiddenAuthorIds: Set<String>
    ): PublishedListingsAnswer {
        listingRequests += ListingRequest(area, limit, hiddenAuthorIds)
        beforeListingsAnswer(area)
        listingsOutage?.let { return PublishedListingsAnswer.Failed(it) }
        return PublishedListingsAnswer.Listings(
            listings.filter { it.publication?.authorId !in hiddenAuthorIds }.take(limit)
        )
    }

    override suspend fun hike(listing: CommunityListing, stagingDirectoryPath: String): PublishedHikeAnswer {
        hikeRequests += listing.id
        val outage = hikeOutage
        val contents = contentsById[listing.id]?.takeIf { listing.id !in goneListingIds }
        return when {
            outage != null -> PublishedHikeAnswer.Failed(outage)
            contents == null -> PublishedHikeAnswer.Gone
            else -> PublishedHikeAnswer.Loaded(contents.copy(photos = staged(contents.photos, stagingDirectoryPath)))
        }
    }

    override suspend fun contributedPhotos(
        listingId: String,
        hiddenAuthorIds: Set<String>,
        stagingDirectoryPath: String
    ): ContributedPhotosAnswer {
        contributionRequests += listingId
        contributionsOutage?.let { return ContributedPhotosAnswer.Failed(it) }
        val photos = contributionsByListingId[listingId].orEmpty()
            .filter { it.sharedBy?.authorId !in hiddenAuthorIds }
        return ContributedPhotosAnswer.Photos(staged(photos, stagingDirectoryPath))
    }

    /** A photo given a local path keeps it; one with an empty path stays undownloaded; others are written. */
    private fun staged(photos: List<CommonsTrailPhoto>, directory: String): List<CommonsTrailPhoto> =
        photos.map { photo ->
            when {
                photo.localFilePath == "" -> photo.copy(localFilePath = null)
                photo.localFilePath != null -> photo
                else -> {
                    val file = File(directory, "${photo.id.replace(':', '-')}.jpeg")
                    file.parentFile?.mkdirs()
                    file.writeBytes(CommunityTestFixtures.TINY_JPEG_BYTES)
                    photo.copy(localFilePath = file.absolutePath)
                }
            }
        }

    data class ListingRequest(val area: CommunitySearchArea, val limit: Int, val hiddenAuthorIds: Set<String>)
}

/**
 * Two hikes other hikers published near Berchtesgaden, one with two photos and one with none,
 * shared by JVM and Android tests.
 */
object PublishedHikeFixtures {
    const val SUNRISE_ID = "published-sunrise"
    const val SUNRISE_AUTHOR_ID = "_author-anna"
    const val SUNRISE_AUTHOR_NAME = "Anna"
    const val RIDGE_ID = "published-ridge"
    const val RIDGE_AUTHOR_ID = "_author-jonas"
    const val RIDGE_AUTHOR_NAME = "Jonas"
    const val CONTRIBUTOR_ID = "_author-mia"
    const val CONTRIBUTOR_NAME = "Mia"
    private const val HIKE_DATE_MILLIS = 1_719_800_000_000L
    private const val PUBLISHED_AT_MILLIS = 1_720_400_000_000L
    private const val PHOTO_STEP_MILLIS = 600_000L

    fun sunriseRoute(): List<RouteCoordinate> = listOf(
        RouteCoordinate(latitude = 47.6420, longitude = 12.9880, elevationMeters = 820.0),
        RouteCoordinate(latitude = 47.6450, longitude = 12.9930, elevationMeters = 905.0),
        RouteCoordinate(latitude = 47.6490, longitude = 12.9990, elevationMeters = 1010.0),
        RouteCoordinate(latitude = 47.6520, longitude = 13.0050, elevationMeters = 1105.0)
    )

    fun ridgeRoute(): List<RouteCoordinate> = listOf(
        RouteCoordinate(latitude = 47.7480, longitude = 12.8010, elevationMeters = 600.0),
        RouteCoordinate(latitude = 47.7530, longitude = 12.8100, elevationMeters = 980.0),
        RouteCoordinate(
            latitude = 47.7580,
            longitude = 12.8190,
            elevationMeters = 1420.0,
            boundary = RouteBoundary.PAUSED
        ),
        RouteCoordinate(latitude = 47.7610, longitude = 12.8260, elevationMeters = 1610.0)
    )

    fun sunrise(): CommunityListing = listing(
        id = SUNRISE_ID,
        title = "Steinerne Agnes at Sunrise",
        route = sunriseRoute(),
        publication = CommunityPublication(
            submissionId = "submission-sunrise",
            authorId = SUNRISE_AUTHOR_ID,
            authorName = SUNRISE_AUTHOR_NAME,
            hikeDateEpochMillis = HIKE_DATE_MILLIS,
            photoCount = 2,
            publishedAtEpochMillis = PUBLISHED_AT_MILLIS
        )
    )

    fun ridge(): CommunityListing = listing(
        id = RIDGE_ID,
        title = "Lattengebirge in Two Days",
        route = ridgeRoute(),
        publication = CommunityPublication(
            submissionId = "submission-ridge",
            authorId = RIDGE_AUTHOR_ID,
            authorName = RIDGE_AUTHOR_NAME,
            hikeDateEpochMillis = null,
            photoCount = 0,
            publishedAtEpochMillis = PUBLISHED_AT_MILLIS
        )
    )

    fun listings(): List<CommunityListing> = listOf(sunrise(), ridge())

    /** The photos the sunrise hike came with: the first pinned on the trail, the second without a pin. */
    fun sunrisePhotos(): List<CommonsTrailPhoto> = listOf(
        sharedPhoto(
            id = "community:$SUNRISE_ID:0",
            index = 0,
            coordinate = GeoCoordinate(latitude = 47.6450, longitude = 12.9930),
            sharedBy = SharedPhotoAuthor(SUNRISE_AUTHOR_ID, SUNRISE_AUTHOR_NAME, SUNRISE_ID)
        ),
        sharedPhoto(
            id = "community:$SUNRISE_ID:1",
            index = 1,
            coordinate = GeoCoordinate(latitude = 47.6420, longitude = 12.9880),
            sharedBy = SharedPhotoAuthor(SUNRISE_AUTHOR_ID, SUNRISE_AUTHOR_NAME, SUNRISE_ID, hasLocation = false)
        )
    )

    /** A photo another hiker added to [listingId], curated or published. */
    fun contributedPhoto(listingId: String, authorId: String = CONTRIBUTOR_ID, name: String = CONTRIBUTOR_NAME) =
        sharedPhoto(
            id = "community:contribution-$authorId:0",
            index = 0,
            coordinate = GeoCoordinate(latitude = 47.6740, longitude = 13.0190),
            sharedBy = SharedPhotoAuthor(
                authorId = authorId,
                name = name,
                listingId = listingId,
                contributionId = "contribution-$authorId"
            )
        )

    fun contents(): Map<String, PublishedHikeContents> = mapOf(
        SUNRISE_ID to PublishedHikeContents(
            route = sunriseRoute(),
            notes = "Left at four to reach the ridge for sunrise.",
            photos = sunrisePhotos()
        ),
        RIDGE_ID to PublishedHikeContents(route = ridgeRoute())
    )

    private fun listing(
        id: String,
        title: String,
        route: List<RouteCoordinate>,
        publication: CommunityPublication
    ): CommunityListing {
        val coordinates = route.map { it.coordinate }
        return CommunityListing(
            id = id,
            origin = CommunityOrigin.COMMUNITY,
            title = title,
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            trailhead = coordinates.first(),
            route = route.map { RouteCoordinate(it.latitude, it.longitude) },
            bounds = CuratedTrailBoundingBox.from(coordinates),
            hasMeasuredElevation = true,
            publication = publication
        )
    }

    private fun sharedPhoto(
        id: String,
        index: Int,
        coordinate: GeoCoordinate,
        sharedBy: SharedPhotoAuthor
    ): CommonsTrailPhoto = CommonsTrailPhoto(
        id = id,
        pageId = index,
        coordinate = coordinate,
        capturedAtEpochMillis = HIKE_DATE_MILLIS + index * PHOTO_STEP_MILLIS,
        thumbnailUrl = "",
        credit = CommonsTrailPhoto.sharedCredit(sharedBy.name),
        sharedBy = sharedBy
    )
}
