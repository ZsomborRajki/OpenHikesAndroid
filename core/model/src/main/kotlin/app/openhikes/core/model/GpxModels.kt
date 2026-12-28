package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * Resource bounds enforced when parsing untrusted GPX files.
 */
data class GpxImportLimits(
    val maxFileSizeBytes: Int = STANDARD_MAX_FILE_SIZE_BYTES,
    val maxPointCount: Int = STANDARD_MAX_POINT_COUNT,
    val maxTrackCount: Int = STANDARD_MAX_TRACK_COUNT,
    val maxPlaces: Int = STANDARD_MAX_PLACES,
    val maxPhotos: Int = STANDARD_MAX_PLACES,
    /**
     * Fails the parse as too large when there are more places or photo markers than the bounds,
     * instead of keeping the first ones; a restore must bring back everything or nothing.
     */
    val rejectExcessWaypoints: Boolean = false
) {
    companion object {
        private const val BYTES_PER_MIB = 1024 * 1024
        const val STANDARD_MAX_FILE_SIZE_BYTES = 32 * BYTES_PER_MIB
        const val STANDARD_MAX_POINT_COUNT = 500_000
        const val STANDARD_MAX_TRACK_COUNT = 50
        const val STANDARD_MAX_PLACES = 200
    }
}

/**
 * Domain failure reasons when importing a GPX document.
 */
enum class GpxImportFailure {
    MULTIPLE_TRACKS,
    NO_USABLE_POINTS,
    TOO_LARGE,
    TOO_SHORT,
    UNREADABLE,

    /** The device refused to keep what the file holds (a full disk), so no hike of it was imported. */
    NOT_SAVED,

    /**
     * The hike library could not be opened this launch, which runs on temporary storage (see
     * `LibraryStorage`): an imported hike would be gone at the next launch, so nothing is imported.
     */
    LIBRARY_UNAVAILABLE
}

/**
 * The place details carried by a GPX `<wpt>`.
 */
@Serializable
data class GpxWaypoint(
    val coordinate: GeoCoordinate,
    val elevationMeters: Double? = null,
    val name: String = "",
    val symbol: String? = null,
    val note: String = "",
    val osm: TrailPlaceOsm? = null
)

/**
 * Parsed `<wpt>` photo marker from a GPX file (records where & when a photo was taken, without pixels).
 *
 * [archiveHref] is the relative `<link href>` (e.g. `Photos/photo-1.jpeg`) a hike archive writes for a
 * photograph whose file travels beside the `.gpx`; a lone `.gpx` has nothing to resolve it against.
 *
 * [capturedAtEpochMillis] is `null` when the file's time for it cannot be one ([PlausibleTimestamp]);
 * the photo then takes the hike's date, unless its own file in an archive says when it was taken.
 */
data class GpxPhotoWaypoint(
    val coordinate: GeoCoordinate,
    val capturedAtEpochMillis: Long?,
    val authorName: String? = null,
    val sourceUrl: String? = null,
    val licenseName: String? = null,
    val archiveHref: String? = null
)

/**
 * Single parsed GPX track or route ready to persist as a [Hike].
 */
data class GpxTrack(
    val name: String?,
    val trackDescription: String?,
    val author: String?,
    val keywords: String?,
    val startTimeEpochMillis: Long?,
    val route: List<RouteCoordinate>,
    val distanceMeters: Double,
    val places: List<GpxWaypoint> = emptyList(),
    val photos: List<GpxPhotoWaypoint> = emptyList()
) {
    /** A line needs at least one pair of consecutive points in the same segment. */
    fun hasLine(): Boolean = route.asSequence().drop(1).any { !it.isPauseBoundary }
}

/**
 * GPX 1.1 document payload prepared for sharing or saving.
 */
data class ExportedGpx(val fileName: String, val xml: String)

/**
 * The two files a hike leaves OpenHikes as, whether it is shared to another app or saved to
 * Files, with the MIME type each one is handed over with.
 *
 * Android maps no MIME type to `.gpx`, so a GPX file is always named [GPX] explicitly rather
 * than left to the platform's extension lookup.
 */
enum class HikeExportFormat(val mimeType: String) {
    /** The route as a GPX 1.1 file, with its places as waypoints. */
    GPX("application/gpx+xml"),

    /** The route with its original photographs, as a `.zip` archive. */
    PHOTO_ARCHIVE("application/zip")
}

/**
 * The files in a hike archive's photo folder left out for one reason: how many, and the names of the
 * first [MAX_NAMES] as the archive gives them, which are untrusted text.
 */
@Serializable
data class LeftOutPhotos(val count: Int = 0, val fileNames: List<String> = emptyList()) {
    companion object {
        const val MAX_NAMES = 3
    }
}

/**
 * Outcome of importing one or more hikes from GPX bytes or URI.
 */
sealed interface GpxImportResult {
    /**
     * The hikes a file became, in the file's order: none when the hiker chose no track of a file
     * holding several. [offeredTrackCount] is how many tracks the file offered, [waypointsOffTrack]
     * how many of its waypoints lie on none of them, [placesPastLimit] how many places on the kept
     * tracks were left out past [GpxImportLimits.maxPlaces], and [photoMarkersPastLimit] how many
     * photo markers on them were left out past [GpxImportLimits.maxPhotos], each counted against
     * its own cap. [photosLeftOut] is how many pictures in a hike archive were somebody else's, by
     * the archive's own credits, but carried a credit that could not be kept, so they were left out
     * rather than shown as the hiker's own. [unopenedPhotos] are the archive's pictures left out
     * because Android cannot open them, and [tooLargePhotos] those past the size one photo may have; the
     * place such a photo was taken is kept, when the file has it.
     *
     * A waypoint the parse could not place (no usable coordinate) never reaches a track, so it is
     * in none of these counts; nor is a photo marker whose picture the archive does not hold.
     */
    data class Success(
        val importedHikes: List<HikeSummary>,
        val offeredTrackCount: Int = importedHikes.size,
        val waypointsOffTrack: Int = 0,
        val placesPastLimit: Int = 0,
        val photoMarkersPastLimit: Int = 0,
        val photosLeftOut: Int = 0,
        val unopenedPhotos: LeftOutPhotos = LeftOutPhotos(),
        val tooLargePhotos: LeftOutPhotos = LeftOutPhotos()
    ) : GpxImportResult

    data class Failure(val reason: GpxImportFailure) : GpxImportResult
}
