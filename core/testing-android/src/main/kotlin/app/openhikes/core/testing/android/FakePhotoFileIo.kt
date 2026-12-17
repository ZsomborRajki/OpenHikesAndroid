package app.openhikes.core.testing.android

import app.openhikes.core.data.PhotoFileIo
import app.openhikes.core.data.PickedImagePayload
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred

/**
 * In-memory [PhotoFileIo] for ViewModel tests: a picked URI reads back the bytes and library
 * identity registered for it, and any other URI reads as nothing, the way an unreadable or
 * oversized pick does.
 */
class FakePhotoFileIo : PhotoFileIo {
    private val pickedByUri = HashMap<String, PickedImagePayload>()
    val writtenByUri: MutableMap<String, ByteArray> = HashMap()

    /** Holds every picked read until completed, so a test can act while picks are being read. */
    var readGate: CompletableDeferred<Unit>? = null

    fun registerPickedUri(uriString: String, bytes: ByteArray, assetLocalIdentifier: String? = null) {
        pickedByUri[uriString] = PickedImagePayload(bytes, assetLocalIdentifier)
    }

    override suspend fun readPickedUri(uriString: String): PickedImagePayload? {
        readGate?.await()
        return pickedByUri[uriString]
    }

    override suspend fun writeBytesToUri(uriString: String, bytes: ByteArray): Result<Unit> {
        writtenByUri[uriString] = bytes
        return Result.success(Unit)
    }

    override suspend fun writeStreamToUri(uriString: String, writer: (OutputStream) -> Unit): Result<Unit> =
        runCatching {
            val out = ByteArrayOutputStream()
            writer(out)
            writtenByUri[uriString] = out.toByteArray()
        }

    override suspend fun deleteUriIfEmpty(uriString: String) {
        if (writtenByUri[uriString]?.isNotEmpty() != true) writtenByUri.remove(uriString)
    }
}
