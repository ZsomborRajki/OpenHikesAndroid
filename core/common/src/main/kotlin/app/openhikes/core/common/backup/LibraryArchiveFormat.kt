package app.openhikes.core.common.backup

import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteMotion
import app.openhikes.core.model.RouteProvenance
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailWalkEndReason
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Layout of a whole-library backup (`OpenHikes Library <date>.zip`):
 *
 *     library.json                       LibraryArchiveManifest
 *     hikes/<n>/hike.json                ArchivedHike, one folder per hike
 *     hikes/<n>/photos/<k>.<ext>         photo originals named by ArchivedPhoto.file
 *     library-complete.json              LibraryArchiveCompletion, always the last entry
 *
 * A zip read as a stream can end cleanly between two entries, so a backup cut short (a full disk,
 * a sync that stopped) would look whole; the completion record, written only after every hike,
 * is what tells a whole backup from one that lost its last hikes.
 *
 * Only portable hike data is written. Device-bound state (`HikeLocalState`, recording and Trail
 * Maker drafts, track journals, offline archives, photo-library asset ids) never is. Folder and file
 * names are counters, never ids or titles, so nothing in a record becomes a path on disk.
 */
object LibraryArchiveLayout {
    const val MANIFEST_FILE_NAME = "library.json"
    const val HIKES_DIRECTORY_NAME = "hikes"
    const val HIKE_RECORD_FILE_NAME = "hike.json"
    const val PHOTOS_DIRECTORY_NAME = "photos"
    const val COMPLETION_FILE_NAME = "library-complete.json"
    const val FORMAT_ID = "openhikes-library"
    const val CURRENT_VERSION = 1

    fun hikeDirectory(index: Int): String = "$HIKES_DIRECTORY_NAME/$index"

    fun photoFile(index: Int, extension: String): String = "$PHOTOS_DIRECTORY_NAME/$index.$extension"
}

@Serializable
data class LibraryArchiveManifest(
    val format: String = LibraryArchiveLayout.FORMAT_ID,
    val version: Int = LibraryArchiveLayout.CURRENT_VERSION,
    val createdAtEpochMillis: Long,
    val hikeCount: Int
)

/**
 * Written after the last hike: how many hike records and photo originals the backup holds, so a
 * restore can tell it received all of them.
 */
@Serializable
data class LibraryArchiveCompletion(val hikeCount: Int, val photoCount: Int)

/**
 * One hike's portable record: the `hikes` row, its current, original (pre-edit), and raw
 * (unfiltered recording) routes, places, finished walks, and photo metadata.
 *
 * [routeEdit] and each place's `osm` stay raw JSON so a value this version cannot decode drops
 * only that field on restore, never the whole hike. [commonsPhotosAsked] defaults to `false` when
 * absent from older version-1 backups, treating those hikes as unanswered until Commons answers.
 * [rawRoutePointCount] is how many points [rawRoute] was written with, so `0` says the recording
 * kept no trace; it is `null` in older version-1 backups, where an empty [rawRoute] can also be a
 * trace that was lost.
 */
@Serializable
data class ArchivedHike(
    val id: String,
    val title: String,
    val customName: String? = null,
    val distanceMeters: Double,
    val durationSeconds: Double? = null,
    val dateEpochMillis: Long,
    val style: ArchivedRouteStyle = ArchivedRouteStyle(),
    val autoFollowEnabled: Boolean = true,
    val trackDescription: String? = null,
    val author: String? = null,
    val keywords: String? = null,
    val importedFromListingId: String? = null,
    val commonsPhotosAsked: Boolean = false,
    val routeEdit: JsonElement? = null,
    val surfaceMetersByCategory: Map<String, Double> = emptyMap(),
    val difficultyMetersByGrade: Map<String, Double> = emptyMap(),
    val route: List<ArchivedRoutePoint> = emptyList(),
    val originalRoute: List<ArchivedRoutePoint> = emptyList(),
    val rawRoute: List<ArchivedRoutePoint> = emptyList(),
    val rawRoutePointCount: Int? = null,
    val places: List<ArchivedPlace> = emptyList(),
    val walks: List<ArchivedWalk> = emptyList(),
    val photos: List<ArchivedPhoto> = emptyList(),
    val pendingCommunityPhotos: List<ArchivedPendingCommunityPhoto> = emptyList()
)

/**
 * A Wikimedia Commons photo a community import still owes its hike: the hike keeps offering to
 * fetch it, on this phone or the one a backup is restored to. [creditJson] is kept as stored.
 */
@Serializable
data class ArchivedPendingCommunityPhoto(
    val commonsId: String,
    val pageId: Int,
    @SerialName("lat") val latitude: Double,
    @SerialName("lon") val longitude: Double,
    val capturedAtEpochMillis: Long,
    val thumbnailUrl: String,
    val creditJson: String,
    val distanceAlongRouteMeters: Double? = null
)

@Serializable
data class ArchivedRouteStyle(
    val tintHex: String = RouteTint.DEFAULT_HEX,
    val borderHex: String = RouteBorder.NONE_HEX,
    val widthDp: Double = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
    val linePattern: String = RouteLinePattern.Default.id
)

@Serializable
data class ArchivedRoutePoint(
    @SerialName("lat") val latitude: Double,
    @SerialName("lon") val longitude: Double,
    @SerialName("ele") val elevationMeters: Double? = null,
    @SerialName("time") val timestampEpochMillis: Long? = null,
    val motion: RouteMotion? = null,
    val provenance: RouteProvenance? = null,
    val boundary: RouteBoundary? = null
) {
    fun toRouteCoordinate(): RouteCoordinate = RouteCoordinate(
        latitude = latitude,
        longitude = longitude,
        elevationMeters = elevationMeters,
        timestampEpochMillis = timestampEpochMillis,
        motion = motion,
        provenance = provenance,
        boundary = boundary
    )

    companion object {
        fun from(point: RouteCoordinate): ArchivedRoutePoint = ArchivedRoutePoint(
            latitude = point.latitude,
            longitude = point.longitude,
            elevationMeters = point.elevationMeters?.takeIf { it.isFinite() },
            timestampEpochMillis = point.timestampEpochMillis,
            motion = point.motion,
            provenance = point.provenance,
            boundary = point.boundary
        )
    }
}

@Serializable
data class ArchivedPlace(
    val id: String,
    @SerialName("lat") val latitude: Double,
    @SerialName("lon") val longitude: Double,
    @SerialName("ele") val elevationMeters: Double? = null,
    val name: String = "",
    val symbol: String? = null,
    val note: String = "",
    val osm: JsonElement? = null,
    val createdAtEpochMillis: Long = 0L
)

@Serializable
data class ArchivedWalk(
    val id: String,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val coveredIntervals: List<Double> = emptyList(),
    val furthestDistanceMeters: Double = distanceMeters,
    val routeDistanceMeters: Double = distanceMeters,
    val endReason: String = TrailWalkEndReason.ENDED.storedId,
    val routeRevision: String? = null
)

/**
 * A photo's metadata; [file] is the original's path inside its hike folder, or `null` when the
 * photo only records a place or its original was not on the phone that made the backup.
 */
@Serializable
data class ArchivedPhoto(
    val id: String,
    val capturedAtEpochMillis: Long,
    val pathExtension: String = HikePhoto.DEFAULT_PATH_EXTENSION,
    @SerialName("lat") val latitude: Double? = null,
    @SerialName("lon") val longitude: Double? = null,
    val matchEvidence: String? = null,
    val importedFromListingId: String? = null,
    val importedAuthorName: String? = null,
    val sentToCommunityAtEpochMillis: Long? = null,
    val isPlaceOnly: Boolean = false,
    val placeId: String? = null,
    val license: HikePhotoLicense? = null,
    val file: String? = null
)
