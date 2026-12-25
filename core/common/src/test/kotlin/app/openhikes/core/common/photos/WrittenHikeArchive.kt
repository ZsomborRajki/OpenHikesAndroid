package app.openhikes.core.common.photos

import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikePhoto
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset

/** A hike archive kept in memory, for tests that read back what a Save or a share writes. */
internal class WrittenHikeArchive(val fileName: String, val zipBytes: ByteArray)

/** Prepares and writes [hike]'s archive as the app does, dated in UTC. */
internal fun writeHikeArchive(
    hike: Hike,
    readPhotoBytes: (HikePhoto) -> ByteArray?,
    allowedMissingPhotoIds: Set<String> = emptySet()
): WrittenHikeArchive {
    val prepared = HikePhotoArchiveBuilder.prepareArchive(
        hike = hike,
        stem = HikePhotoArchiveBuilder.archiveStem(hike, ZoneOffset.UTC),
        hasPhoto = { photo -> readPhotoBytes(photo) != null },
        photoByteCount = { photo -> readPhotoBytes(photo)?.size?.toLong() },
        allowedMissingPhotoIds = allowedMissingPhotoIds
    )
    val zip = ByteArrayOutputStream()
    prepared.writeTo(zip) { photo -> readPhotoBytes(photo)?.inputStream() }
    return WrittenHikeArchive(fileName = prepared.fileName, zipBytes = zip.toByteArray())
}
