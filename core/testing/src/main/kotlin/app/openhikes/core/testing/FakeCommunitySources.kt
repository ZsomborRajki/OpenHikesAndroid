package app.openhikes.core.testing

import app.openhikes.core.model.CommonsAreaPhotoAnswer
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommonsRouteProgress
import app.openhikes.core.model.CommonsRouteUnansweredException
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.CuratedTrailLookup
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.CuratedTrailTitleAnswer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeNameMatch
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import java.io.File

/**
 * Deterministic in-memory [CuratedTrailSource] for unit and ViewModel tests.
 */
class FakeCuratedTrailSource(
    var trailsOutcome: CuratedTrailOutcome = CuratedTrailOutcome.Trails(emptyList()),
    var byRelationId: Map<Long, CuratedTrail> = emptyMap(),
    var matchingTrails: List<CuratedTrail> = emptyList(),
    /** When set, a [trail] lookup that finds nothing answers with this outage instead of not found. */
    var trailOutage: CuratedTrailOutage? = null
) : CuratedTrailSource {
    val requestedAreas = mutableListOf<CommunitySearchArea>()
    val requestedLimits = mutableListOf<Int>()
    val requestedRelationIds = mutableListOf<Long>()
    val requestedQueries = mutableListOf<String>()
    val requestedTitleAreas = mutableListOf<CommunitySearchArea?>()

    var trailsProvider: (suspend (CommunitySearchArea, Int) -> CuratedTrailOutcome)? = null
    var titleAnswerProvider: (suspend (String, CommunitySearchArea?, Int) -> CuratedTrailTitleAnswer)? = null
    var titleMissingSquares: Boolean = false

    override suspend fun trails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome {
        requestedAreas.add(area)
        requestedLimits.add(limit)
        return trailsProvider?.invoke(area, limit) ?: trailsOutcome
    }

    override suspend fun trail(relationId: Long): CuratedTrailLookup {
        requestedRelationIds.add(relationId)
        val trail = byRelationId[relationId]?.takeIf { it.hasRoute }
            ?: matchingTrails.firstOrNull { it.relationId == relationId && it.hasRoute }
            ?: (trailsOutcome as? CuratedTrailOutcome.Trails)?.trails
                ?.firstOrNull { it.relationId == relationId && it.hasRoute }
        return when {
            trail != null -> CuratedTrailLookup.Found(trail)
            else -> trailOutage?.let(CuratedTrailLookup::Failed) ?: CuratedTrailLookup.NotFound
        }
    }

    override suspend fun trailsMatching(
        query: String,
        area: CommunitySearchArea?,
        limit: Int
    ): CuratedTrailTitleAnswer {
        requestedQueries.add(query)
        requestedTitleAreas.add(area)
        val provider = titleAnswerProvider
        return when {
            provider != null -> provider(query, area, limit)
            HikeNameMatch.key(query.trim()).isEmpty() || limit <= 0 -> CuratedTrailTitleAnswer(emptyList())
            else -> {
                val pool = matchingTrails.ifEmpty {
                    (trailsOutcome as? CuratedTrailOutcome.Trails)?.trails.orEmpty()
                }
                val indices = HikeNameMatch.rankedIndices(names = pool.map { it.title }, query = query)
                CuratedTrailTitleAnswer(
                    trails = indices.take(limit).map { pool[it] },
                    isMissingSquares = titleMissingSquares
                )
            }
        }
    }
}

/**
 * Deterministic in-memory [CommonsPhotoSource] for unit and ViewModel tests.
 */
class FakeCommonsPhotoSource(
    var trailPhotos: List<CommonsTrailPhoto> = emptyList(),
    var areaPhotos: List<CommonsTrailPhoto> = emptyList()
) : CommonsPhotoSource {
    val trailRequests = mutableListOf<List<RouteCoordinate>>()
    val areaRequests = mutableListOf<CommunitySearchArea>()

    /** `false` answers a route as Commons does offline or under Data Saver: not at all. */
    var answersRoutes: Boolean = true

    /** Whether a route's photos are reported one by one as they land, as the live source does. */
    var reportsLandings: Boolean = false

    /** Set, a route's photos are staged with these bytes in the directory asked for, as the live source does. */
    var stagedTrailPhotoBytes: ByteArray? = null

    /** Photos picked along with the route's when [reportsLandings], whose downloads then fail. */
    var undeliveredPhotos: List<CommonsTrailPhoto> = emptyList()

    /** Runs before any photo along a route is picked; a test can suspend here to hold the search. */
    var beforeTrailPick: suspend () -> Unit = {}

    /** Runs after each landing is reported, so a test can act while the rest are still landing. */
    var afterLanding: suspend (CommonsTrailPhoto) -> Unit = {}

    override suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String
    ): List<CommonsTrailPhoto> {
        trailRequests.add(route)
        beforeTrailPick()
        if (!answersRoutes) throw CommonsRouteUnansweredException()
        val bytes = stagedTrailPhotoBytes ?: return trailPhotos
        return trailPhotos.map { stage(it, bytes, stagingDirectoryPath) }
    }

    private fun stage(photo: CommonsTrailPhoto, bytes: ByteArray, directoryPath: String): CommonsTrailPhoto {
        val file = File(directoryPath, "commons-${photo.pageId}.jpg")
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return photo.copy(localFilePath = file.absolutePath)
    }

    override suspend fun photosAlongRoute(
        route: List<RouteCoordinate>,
        stagingDirectoryPath: String,
        onProgress: suspend (CommonsRouteProgress) -> Unit
    ): List<CommonsTrailPhoto> {
        val photos = photosAlongRoute(route, stagingDirectoryPath)
        if (reportsLandings && photos.isNotEmpty()) {
            val walkingOrder = (photos + undeliveredPhotos).sortedBy { it.distanceAlongRouteMeters }
            onProgress(CommonsRouteProgress.Picked(walkingOrder.map { it.copy(localFilePath = null) }))
            for (photo in photos) {
                onProgress(CommonsRouteProgress.Landed(photo))
                afterLanding(photo)
            }
        }
        return photos
    }

    override suspend fun photosInArea(
        area: CommunitySearchArea,
        stagingDirectoryPath: String
    ): List<CommonsTrailPhoto> {
        areaRequests.add(area)
        return areaPhotos
    }

    /** Whether this launch asks about areas at all; see [CommonsPhotoSource.searchesAreas]. */
    override var searchesAreas: Boolean = true

    /** Set, [areaPhotos] answers that Commons could not be asked, as offline or a busy server does. */
    var areaOutage: PlaceSearchOutage? = null

    /** Runs before [areaPhotos] answers; a test can suspend here to hold a search mid-flight. */
    var beforeAreaAnswer: suspend (CommunitySearchArea) -> Unit = {}

    /**
     * [areaPhotos] as the live source answers it: each photo staged as a file in
     * [stagingDirectoryPath] (one given its own path keeps it), or the [areaOutage].
     */
    override suspend fun areaPhotos(area: CommunitySearchArea, stagingDirectoryPath: String): CommonsAreaPhotoAnswer {
        areaRequests.add(area)
        beforeAreaAnswer(area)
        val outage = areaOutage
        if (outage != null) return CommonsAreaPhotoAnswer.Unanswered(outage)
        return CommonsAreaPhotoAnswer.Photos(
            areaPhotos.map { photo ->
                if (photo.localFilePath != null) {
                    photo
                } else {
                    val file = File(stagingDirectoryPath, "area-${photo.pageId}.jpg")
                    file.parentFile?.mkdirs()
                    file.writeBytes(CommunityTestFixtures.TINY_JPEG_BYTES)
                    photo.copy(localFilePath = file.absolutePath)
                }
            }
        )
    }

    /** Bytes [downloadPhoto] stages for each Commons id; an id missing here fails to download. */
    var downloadableBytesById: Map<String, ByteArray> = emptyMap()
    val downloadRequests = mutableListOf<String>()

    /** Runs as each download starts; a test can suspend here to hold one mid-download. */
    var onDownloadStarted: suspend (photoId: String) -> Unit = {}

    override suspend fun downloadPhoto(photo: CommonsTrailPhoto, stagingDirectoryPath: String): CommonsTrailPhoto? {
        downloadRequests.add(photo.id)
        onDownloadStarted(photo.id)
        val bytes = downloadableBytesById[photo.id] ?: return null
        val file = File(stagingDirectoryPath, "commons-${photo.pageId}.jpg")
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return photo.copy(localFilePath = file.absolutePath)
    }
}

/**
 * Deterministic Berchtesgaden/Thumsee curated trail fixtures shared across JVM and Android tests.
 */
object CommunityTestFixtures {
    const val ALMBACHKLAMM_RELATION_ID = 10_411L
    const val GRUENSTEIN_RELATION_ID = 10_446L
    private const val SAMPLE_CAPTURED_AT_MILLIS = 1_720_000_000_000L
    private const val SAMPLE_PHOTO_ONE_PAGE_ID = 9001
    private const val SAMPLE_PHOTO_TWO_PAGE_ID = 9002
    private const val SAMPLE_PHOTO_ONE_LAT = 47.6740
    private const val SAMPLE_PHOTO_ONE_LON = 13.0190
    private const val SAMPLE_PHOTO_TWO_LAT = 47.6810
    private const val SAMPLE_PHOTO_TWO_LON = 13.0120
    private const val SAMPLE_PHOTO_STEP_MILLIS = 60_000L
    private const val SAMPLE_PHOTO_ONE_DISTANCE_METERS = 800.0
    private const val SAMPLE_PHOTO_TWO_DISTANCE_METERS = 1800.0

    /** Valid 1x1 JPEG bytes for image-magic checks and thumbnail fixtures. */
    val TINY_JPEG_BYTES: ByteArray = byteArrayOf(
        0xFF.toByte(),
        0xD8.toByte(),
        0xFF.toByte(),
        0xE0.toByte(),
        0x00,
        0x10,
        'J'.code.toByte(),
        'F'.code.toByte(),
        'I'.code.toByte(),
        'F'.code.toByte(),
        0x00,
        0x01,
        0x01,
        0x00,
        0x00,
        0x01,
        0x00,
        0x01,
        0x00,
        0x00,
        0xFF.toByte(),
        0xD9.toByte()
    )

    fun almbachklammTrail(): CuratedTrail {
        val points = listOf(
            RouteCoordinate(latitude = 47.6680, longitude = 13.0250),
            RouteCoordinate(latitude = 47.6740, longitude = 13.0190),
            RouteCoordinate(latitude = 47.6810, longitude = 13.0120),
            RouteCoordinate(latitude = 47.6750, longitude = 13.0240),
            RouteCoordinate(latitude = 47.6682, longitude = 13.0249)
        )
        val coords = points.map { it.coordinate }
        return CuratedTrail(
            relationId = ALMBACHKLAMM_RELATION_ID,
            title = "Almbachklamm Trail",
            route = points,
            distanceMeters = RouteGeometry.routeLengthMeters(points),
            trailhead = coords.first(),
            bounds = requireNotNull(CuratedTrailBoundingBox.from(coords)),
            facts = CuratedTrailFacts(
                waymark = TrailWaymark(color = WaymarkColor.RED, ref = "411"),
                shape = TrailShape.LOOP,
                from = "Kugelmühle",
                to = "Theresienklause",
                via = "Sulzer Waterfall",
                operatorName = "DAV Berchtesgaden",
                websiteUrl = "https://example.org/almbachklamm"
            ),
            notes = "Gorge boardwalk trail with wooden bridges and waterfall overlooks."
        )
    }

    fun gruensteinTrail(): CuratedTrail {
        val points = listOf(
            RouteCoordinate(latitude = 47.6100, longitude = 12.9780),
            RouteCoordinate(latitude = 47.6150, longitude = 12.9680),
            RouteCoordinate(latitude = 47.6210, longitude = 12.9600)
        )
        val coords = points.map { it.coordinate }
        return CuratedTrail(
            relationId = GRUENSTEIN_RELATION_ID,
            title = "Grünstein Ridge",
            route = points,
            distanceMeters = RouteGeometry.routeLengthMeters(points),
            trailhead = coords.first(),
            bounds = requireNotNull(CuratedTrailBoundingBox.from(coords)),
            facts = CuratedTrailFacts(
                waymark = TrailWaymark(color = WaymarkColor.BLUE, ref = "446"),
                shape = TrailShape.POINT_TO_POINT,
                from = "Hammerstiel",
                to = "Grünsteinhütte"
            )
        )
    }

    fun sampleCommonsPhotos(localFilePath: String? = null): List<CommonsTrailPhoto> = listOf(
        CommonsTrailPhoto(
            id = CommonsTrailPhoto.idForPage(SAMPLE_PHOTO_ONE_PAGE_ID),
            pageId = SAMPLE_PHOTO_ONE_PAGE_ID,
            coordinate = GeoCoordinate(latitude = SAMPLE_PHOTO_ONE_LAT, longitude = SAMPLE_PHOTO_ONE_LON),
            capturedAtEpochMillis = SAMPLE_CAPTURED_AT_MILLIS,
            thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Gorge.jpg/960px-Gorge.jpg",
            credit = CommonsPhotoCredit(
                author = "Clara Berg",
                license = CommonsPhotoLicense(
                    name = "CC BY-SA 4.0",
                    url = "https://creativecommons.org/licenses/by-sa/4.0/",
                    sourceUrl = "https://commons.wikimedia.org/wiki/File:Gorge.jpg",
                    fileSha1 = "abc123"
                )
            ),
            localFilePath = localFilePath,
            distanceAlongRouteMeters = SAMPLE_PHOTO_ONE_DISTANCE_METERS
        ),
        CommonsTrailPhoto(
            id = CommonsTrailPhoto.idForPage(SAMPLE_PHOTO_TWO_PAGE_ID),
            pageId = SAMPLE_PHOTO_TWO_PAGE_ID,
            coordinate = GeoCoordinate(latitude = SAMPLE_PHOTO_TWO_LAT, longitude = SAMPLE_PHOTO_TWO_LON),
            capturedAtEpochMillis = SAMPLE_CAPTURED_AT_MILLIS + SAMPLE_PHOTO_STEP_MILLIS,
            thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/b/b2/Falls.jpg/960px-Falls.jpg",
            credit = CommonsPhotoCredit(
                author = "Lukas Weber",
                license = CommonsPhotoLicense(
                    name = "CC BY 4.0",
                    url = "https://creativecommons.org/licenses/by/4.0/",
                    sourceUrl = "https://commons.wikimedia.org/wiki/File:Falls.jpg",
                    fileSha1 = "def456"
                )
            ),
            localFilePath = localFilePath,
            distanceAlongRouteMeters = SAMPLE_PHOTO_TWO_DISTANCE_METERS
        )
    )
}
