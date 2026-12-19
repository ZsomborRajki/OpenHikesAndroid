package app.openhikes.core.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.TestClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher

internal class TestPhotoLibraryMirror : PhotoLibraryMirror {
    val savedCalls = mutableListOf<Pair<Long, GeoCoordinate?>>()
    var nextAssetId: String = "mirrored-asset-1"
    var nextFailure: Throwable? = null

    override suspend fun saveCameraPhoto(
        jpegBytes: ByteArray,
        capturedAtEpochMillis: Long,
        coordinate: GeoCoordinate?
    ): Result<String> {
        savedCalls.add(capturedAtEpochMillis to coordinate)
        val failure = nextFailure?.also { nextFailure = null }
        return if (failure != null) Result.failure(failure) else Result.success(nextAssetId)
    }
}

internal class TestPhotoFileIo : PhotoFileIo {
    val pickedByUri = HashMap<String, PickedImagePayload>()
    val writtenArchiveByUri = HashMap<String, ByteArray>()
    val deletedUris = mutableListOf<String>()

    override suspend fun readPickedUri(uriString: String): PickedImagePayload? = pickedByUri[uriString]

    override suspend fun copyPickedUriToFile(uriString: String, destination: File): PickedImageFileResult? {
        val payload = pickedByUri[uriString] ?: return null
        if (payload.bytes.isEmpty() || payload.bytes.size > AndroidPhotoFileIo.MAX_IMAGE_BYTES) return null
        destination.parentFile?.mkdirs()
        destination.writeBytes(payload.bytes)
        return PickedImageFileResult(
            byteCount = payload.bytes.size.toLong(),
            assetLocalIdentifier = payload.assetLocalIdentifier
        )
    }

    override suspend fun writeBytesToUri(uriString: String, bytes: ByteArray): Result<Unit> {
        writtenArchiveByUri[uriString] = bytes
        return Result.success(Unit)
    }

    override suspend fun writeStreamToUri(uriString: String, writer: (OutputStream) -> Unit): Result<Unit> =
        runCatching {
            val out = ByteArrayOutputStream()
            writer(out)
            writtenArchiveByUri[uriString] = out.toByteArray()
        }.onFailure {
            writtenArchiveByUri.remove(uriString)
            deletedUris += uriString
        }

    override suspend fun deleteUriIfEmpty(uriString: String) {
        if (writtenArchiveByUri[uriString]?.isNotEmpty() == true) return
        writtenArchiveByUri.remove(uriString)
        deletedUris += uriString
    }
}

internal fun createTestPhotoStore(
    dispatcher: CoroutineDispatcher,
    context: Context = ApplicationProvider.getApplicationContext()
): Pair<File, HikePhotoStore> {
    val dir = File(context.cacheDir, "test_photos_${UUID.randomUUID()}").apply { mkdirs() }
    return dir to DiskHikePhotoStore(
        rootDir = dir,
        ioDispatcher = dispatcher,
        defaultDispatcher = dispatcher
    )
}

internal fun createTestStagingManager(
    dispatcher: CoroutineDispatcher,
    context: Context = ApplicationProvider.getApplicationContext()
): CommunityStagingManager = CommunityStagingManager(context = context, clock = TestClock(), ioDispatcher = dispatcher)

/**
 * Third-party image provider serving files by URI path, standing in for a gallery or cloud app
 * whose own picture IDs can collide with another provider's. [rowIdQueryFails] makes its `_id`
 * query throw, as some providers do.
 */
internal class TestPictureProvider : ContentProvider() {
    val filesByPath = HashMap<String, File>()
    var rowIdQueryFails = false

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        check(!rowIdQueryFails) { "Row ID query refused" }
        return MatrixCursor(arrayOf(BaseColumns._ID)).apply { addRow(arrayOf(uri.lastPathSegment)) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = filesByPath[uri.path] ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0
}
