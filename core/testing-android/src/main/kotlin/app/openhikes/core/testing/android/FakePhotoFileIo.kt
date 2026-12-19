package app.openhikes.core.testing.android

import app.openhikes.core.data.PhotoFileIo
import app.openhikes.core.data.PickedImageFileResult
import app.openhikes.core.data.PickedImagePayload
import app.openhikes.core.data.StagedPlacePhotoStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred

/**
 * In-memory [PhotoFileIo] for ViewModel tests: a picked URI reads back the bytes and library
 * identity registered for it, and any other URI reads as nothing, the way an unreadable or
 * oversized pick does.
 */
class FakePhotoFileIo : PhotoFileIo {
    private val pickedByUri = HashMap<String, PickedImagePayload>()
    private val pickedFilesByUri = HashMap<String, Pair<File, String?>>()
    val writtenByUri: MutableMap<String, ByteArray> = HashMap()

    /** Holds every picked read until completed, so a test can act while picks are being read. */
    var readGate: CompletableDeferred<Unit>? = null

    /** Optional per-image size limit override for size-rejection tests. */
    var maxImageBytes: Int = StagedPlacePhotoStore.MAX_IMAGE_BYTES

    fun registerPickedUri(uriString: String, bytes: ByteArray, assetLocalIdentifier: String? = null) {
        pickedByUri[uriString] = PickedImagePayload(bytes, assetLocalIdentifier)
    }

    /**
     * Registers a disk-backed file for [uriString] so large-batch tests can stream directly from
     * disk without retaining the seeded payloads in the fake's heap map.
     */
    fun registerPickedFile(uriString: String, sourceFile: File, assetLocalIdentifier: String? = null) {
        pickedFilesByUri[uriString] = sourceFile to assetLocalIdentifier
    }

    override suspend fun readPickedUri(uriString: String): PickedImagePayload? {
        readGate?.await()
        return pickedByUri[uriString]
    }

    override suspend fun copyPickedUriToFile(uriString: String, destination: File): PickedImageFileResult? {
        readGate?.await()
        val fileEntry = pickedFilesByUri[uriString]
        return when {
            fileEntry != null -> copyFileSource(fileEntry.first, fileEntry.second, destination)
            else -> pickedByUri[uriString]?.let { copyPayloadToFile(it, destination) }
        }
    }

    private fun copyPayloadToFile(payload: PickedImagePayload, destination: File): PickedImageFileResult? {
        if (payload.bytes.isEmpty() || payload.bytes.size > maxImageBytes) return null
        return try {
            destination.parentFile?.mkdirs()
            destination.writeBytes(payload.bytes)
            PickedImageFileResult(
                byteCount = payload.bytes.size.toLong(),
                assetLocalIdentifier = payload.assetLocalIdentifier
            )
        } catch (_: IOException) {
            runCatching { destination.delete() }
            null
        }
    }

    private fun copyFileSource(source: File, assetId: String?, destination: File): PickedImageFileResult? {
        if (!source.isFile || source.length() <= 0L || source.length() > maxImageBytes.toLong()) return null
        return try {
            destination.parentFile?.mkdirs()
            val copied = source.inputStream().use { input ->
                destination.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            PickedImageFileResult(byteCount = copied, assetLocalIdentifier = assetId)
        } catch (_: IOException) {
            runCatching { destination.delete() }
            null
        }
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
