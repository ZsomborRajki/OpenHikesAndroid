package app.openhikes.core.data

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.model.PhotoLibraryAsset
import java.security.MessageDigest
import java.time.ZoneId
import java.util.HexFormat
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface PickedPhotoRead {
    data object Unreadable : PickedPhotoRead

    data object NoCaptureTime : PickedPhotoRead

    class Candidate(val asset: PhotoLibraryAsset, val contentDigest: String, val thumbnailBytes: ByteArray) :
        PickedPhotoRead
}

/**
 * Reads only the URI the picker handed back, using the same byte limit and asset identity as
 * Add Photos. The picker may redact GPS. A provider's library date may be a time of import;
 * only the camera's original capture metadata supplies time for a match.
 */
class PickedPhotoMatchReader @Inject constructor(
    private val photoFileIo: PhotoFileIo,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    // Serialize the bounded provider reads and thumbnail decoding for this review.
    private val readerLock = Mutex()

    suspend fun inspect(uri: String, fallbackZone: ZoneId): PickedPhotoRead = readerLock.withLock {
        val payload = photoFileIo.readPickedUri(uri) ?: return@withLock PickedPhotoRead.Unreadable
        withContext(defaultDispatcher) {
            if (ImageDataFormat.detectExtension(payload.bytes) == null) {
                return@withContext PickedPhotoRead.Unreadable
            }
            val metadata = PhotoMetadataCodec.readMatchingMetadata(payload.bytes, fallbackZone)
            val capturedAt = metadata.capturedAtEpochMillis ?: return@withContext PickedPhotoRead.NoCaptureTime
            val digest = contentDigest(payload.bytes)
            val asset = PhotoLibraryAsset(assetIdentity(payload, digest), capturedAt, metadata.coordinate)
            val thumbnail = PhotoBitmapEncoder.renderThumbnailJpeg(payload.bytes, PREVIEW_EDGE_PX)
                ?: return@withContext PickedPhotoRead.Unreadable
            PickedPhotoRead.Candidate(asset, digest, thumbnail)
        }
    }

    /** Rechecks that the bytes and identity are the ones the hiker previewed. */
    suspend fun readForImport(uri: String, expectedAssetId: String, expectedDigest: String): ByteArray? =
        readerLock.withLock { readUnchanged(uri, expectedAssetId, expectedDigest) }

    suspend fun readThumbnail(uri: String, expectedAssetId: String, expectedDigest: String): ByteArray? =
        readerLock.withLock {
            val bytes = readUnchanged(uri, expectedAssetId, expectedDigest) ?: return@withLock null
            withContext(defaultDispatcher) { PhotoBitmapEncoder.renderThumbnailJpeg(bytes, PREVIEW_EDGE_PX) }
        }

    private suspend fun readUnchanged(uri: String, expectedAssetId: String, expectedDigest: String): ByteArray? {
        val payload = photoFileIo.readPickedUri(uri) ?: return null
        return withContext(defaultDispatcher) {
            payload.bytes.takeIf {
                assetIdentity(payload, expectedDigest) == expectedAssetId && contentDigest(it) == expectedDigest
            }
        }
    }

    // With no provider identity, only exact byte matches may be treated as the same pick.
    private fun assetIdentity(payload: PickedImagePayload, digest: String): String =
        payload.assetLocalIdentifier ?: "picked-content:$digest"

    private fun contentDigest(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return HexFormat.of().formatHex(digest)
    }

    private companion object {
        const val PREVIEW_EDGE_PX = 256
    }
}
