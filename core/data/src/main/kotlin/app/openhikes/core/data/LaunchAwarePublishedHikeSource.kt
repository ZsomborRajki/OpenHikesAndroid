package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityOrigin
import app.openhikes.core.model.CommunityPublication
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.ContributedPhotosAnswer
import app.openhikes.core.model.PublishedHikeAnswer
import app.openhikes.core.model.PublishedHikeContents
import app.openhikes.core.model.PublishedHikeSource
import app.openhikes.core.model.PublishedListingsAnswer
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.SharedPhotoAuthor
import app.openhikes.core.network.CloudKitPublishedHikeSource
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * The [PublishedHikeSource] the app uses: [CloudKitPublishedHikeSource], except that an automated
 * test never reaches the public database, which has no sandbox. Under a UI test it reads nothing,
 * unless the launch names [CommunityScenarios.PUBLISHED], which serves [SEEDED_HIKES] from here.
 */
@Singleton
internal class LaunchAwarePublishedHikeSource @Inject constructor(
    private val cloudKit: CloudKitPublishedHikeSource,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : PublishedHikeSource {
    private val isSeeded: Boolean
        get() = launchConfigHolder.current.value.communityScenarioName == CommunityScenarios.PUBLISHED

    private val readsCloudKit: Boolean
        get() = launchConfigHolder.current.value.let { !it.isUiTesting && it.communityScenarioName == null }

    override val isConfigured: Boolean
        get() = isSeeded || (readsCloudKit && cloudKit.isConfigured)

    override suspend fun listings(
        area: CommunitySearchArea,
        limit: Int,
        hiddenAuthorIds: Set<String>
    ): PublishedListingsAnswer = when {
        isSeeded -> PublishedListingsAnswer.Listings(
            SEEDED_HIKES.filter { it.publication?.authorId !in hiddenAuthorIds }.take(limit.coerceAtLeast(0))
        )
        isConfigured -> cloudKit.listings(area, limit, hiddenAuthorIds)
        else -> PublishedListingsAnswer.Listings(emptyList())
    }

    override suspend fun hike(listing: CommunityListing, stagingDirectoryPath: String): PublishedHikeAnswer = when {
        isSeeded -> seededHike(listing, File(stagingDirectoryPath))
        isConfigured -> cloudKit.hike(listing, stagingDirectoryPath)
        else -> PublishedHikeAnswer.Gone
    }

    override suspend fun contributedPhotos(
        listingId: String,
        hiddenAuthorIds: Set<String>,
        stagingDirectoryPath: String
    ): ContributedPhotosAnswer = when {
        isSeeded || !isConfigured -> ContributedPhotosAnswer.Photos(emptyList())
        else -> cloudKit.contributedPhotos(listingId, hiddenAuthorIds, stagingDirectoryPath)
    }

    private suspend fun seededHike(listing: CommunityListing, directory: File): PublishedHikeAnswer {
        val seeded = SEEDED_HIKES.firstOrNull { it.id == listing.id && it.publication != null }
            ?: return PublishedHikeAnswer.Gone
        val publication = checkNotNull(seeded.publication)
        val photos = withContext(ioDispatcher) {
            directory.mkdirs()
            List(publication.photoCount) { index ->
                val file = File(directory, "published-${seeded.id}-$index.jpeg")
                file.writeBytes(SeededPhotoGenerator.generateJpeg(SEEDED_PHOTO_SEED + index))
                val spot = seeded.route[(index + 1).coerceAtMost(seeded.route.lastIndex)].coordinate
                CommonsTrailPhoto(
                    id = "community:${publication.submissionId}:$index",
                    pageId = index,
                    coordinate = spot,
                    capturedAtEpochMillis = (publication.hikeDateEpochMillis ?: 0L) + index * HOUR_MILLIS,
                    thumbnailUrl = "",
                    credit = CommonsTrailPhoto.sharedCredit(publication.authorName),
                    localFilePath = file.absolutePath,
                    sharedBy = SharedPhotoAuthor(
                        authorId = publication.authorId,
                        name = publication.authorName,
                        listingId = seeded.id
                    )
                )
            }
        }
        return PublishedHikeAnswer.Loaded(
            PublishedHikeContents(route = seeded.route, notes = SEEDED_NOTES, photos = photos)
        )
    }

    companion object {
        const val SEEDED_SUNRISE_ID = "seeded-community-hike-sunrise"
        const val SEEDED_TWO_DAYS_ID = "seeded-community-hike-two-days"
        const val SEEDED_SUNRISE_AUTHOR = "Anna"
        const val SEEDED_SUNRISE_AUTHOR_ID = "_seeded-author-anna"
        private const val SEEDED_NOTES = "Up before dawn for the light on the Steinerne Agnes."
        private const val SEEDED_PHOTO_SEED = 92_000
        private const val HOUR_MILLIS = 3_600_000L
        private const val BASE_LAT = 47.7235
        private const val BASE_LON = 12.8262
        private const val HIKE_DATE_MILLIS = 1_720_000_000_000L
        private const val PUBLISHED_MILLIS = 1_720_600_000_000L

        val SEEDED_HIKES: List<CommunityListing> = listOf(
            seeded(
                id = SEEDED_SUNRISE_ID,
                title = "Steinerne Agnes at Sunrise",
                author = SEEDED_SUNRISE_AUTHOR,
                authorId = SEEDED_SUNRISE_AUTHOR_ID,
                photoCount = 2,
                route = listOf(
                    RouteCoordinate(BASE_LAT, BASE_LON, elevationMeters = 880.0),
                    RouteCoordinate(BASE_LAT + 0.004, BASE_LON + 0.002, elevationMeters = 1_010.0),
                    RouteCoordinate(BASE_LAT + 0.008, BASE_LON + 0.006, elevationMeters = 1_140.0),
                    RouteCoordinate(BASE_LAT + 0.011, BASE_LON + 0.011, elevationMeters = 1_220.0)
                )
            ),
            seeded(
                id = SEEDED_TWO_DAYS_ID,
                title = "Lattengebirge in Two Days",
                author = "Jonas",
                authorId = "_seeded-author-jonas",
                photoCount = 0,
                route = listOf(
                    RouteCoordinate(BASE_LAT - 0.006, BASE_LON - 0.004, elevationMeters = 760.0),
                    RouteCoordinate(BASE_LAT - 0.002, BASE_LON - 0.010, elevationMeters = 900.0),
                    RouteCoordinate(
                        BASE_LAT + 0.001,
                        BASE_LON - 0.015,
                        elevationMeters = 1_050.0,
                        boundary = RouteBoundary.PAUSED
                    ),
                    RouteCoordinate(BASE_LAT + 0.005, BASE_LON - 0.020, elevationMeters = 1_120.0)
                )
            )
        )

        @Suppress("LongParameterList")
        private fun seeded(
            id: String,
            title: String,
            author: String,
            authorId: String,
            photoCount: Int,
            route: List<RouteCoordinate>
        ): CommunityListing = CommunityListing(
            id = id,
            origin = CommunityOrigin.COMMUNITY,
            title = title,
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            trailhead = route.first().coordinate,
            route = route,
            publication = CommunityPublication(
                submissionId = "$id-submission",
                authorId = authorId,
                authorName = author,
                hikeDateEpochMillis = HIKE_DATE_MILLIS,
                photoCount = photoCount,
                publishedAtEpochMillis = PUBLISHED_MILLIS
            )
        )
    }
}
