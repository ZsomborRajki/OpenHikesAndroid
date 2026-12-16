package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.TestClock
import java.io.ByteArrayOutputStream
import java.io.File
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
