package app.openhikes.core.data

import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.HikeId
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.Json

/**
 * How a downloaded Wikimedia Commons photo becomes a hike's photo: the staged file is read back and
 * its format checked, and the row carries the author and the license. The license alone keeps a copy
 * out of anything the hiker publishes (see `HikePhoto.isOwn`), and a copy is never mirrored into the
 * device photo library: it is somebody else's picture. Used by *Add to My Hikes*
 * ([CommunityImportStore]) and by a hike's first open ([HikeCommonsPhotoStore]), which may both
 * reach for the same photo of the same hike.
 */
internal object CommonsPhotoCopy {
    /** The staged download at [localPath], or `null` when it is missing or not an image. */
    fun readStaged(localPath: String?): StagedCommonsPhoto? {
        val file = localPath?.let(::File)?.takeIf { it.isFile }
        val bytes = file?.let { runCatching { it.readBytes() }.getOrNull() }
        val extension = bytes?.let(ImageDataFormat::detectExtension)
        return if (bytes != null && extension != null) StagedCommonsPhoto(bytes, extension) else null
    }

    /**
     * The same photo on the same hike always gets the same id, so a copy is never attached twice
     * however often Commons reports it and whichever store copies it. Photos already on hikes carry
     * these ids: another way to make them would attach each of those photos once more.
     */
    fun stablePhotoId(hikeId: HikeId, commonsId: String): String =
        UUID.nameUUIDFromBytes("${hikeId.value}/$commonsId".toByteArray(Charsets.UTF_8)).toString()

    fun entity(
        photo: CommonsTrailPhoto,
        photoId: String,
        hikeId: HikeId,
        extension: String,
        listingId: String?,
        nowEpochMillis: Long
    ): HikePhotoEntity = HikePhotoEntity(
        id = photoId,
        hikeId = hikeId.value,
        capturedAtEpochMillis = photo.capturedAtEpochMillis.takeIf { it > 0L } ?: nowEpochMillis,
        pathExtension = extension,
        latitude = photo.coordinate.latitude,
        longitude = photo.coordinate.longitude,
        assetLocalIdentifier = null,
        matchEvidenceId = null,
        importedFromListingId = listingId,
        importedAuthorName = photo.credit.author,
        sentToCommunityAtEpochMillis = null,
        isPlaceOnly = false,
        placeId = null,
        licenseJson = Json.encodeToString(photo.toHikePhotoLicense())
    )
}

/** A staged Commons download read back, with the file extension its bytes call for. */
internal class StagedCommonsPhoto(val bytes: ByteArray, val extension: String)
