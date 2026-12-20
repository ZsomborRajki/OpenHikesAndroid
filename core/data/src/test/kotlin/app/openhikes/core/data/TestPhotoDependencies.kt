package app.openhikes.core.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import androidx.core.graphics.createBitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.HikeArchiveTooLargeException
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async

internal class TestPhotoLibraryMirror : PhotoLibraryMirror {
    val savedCalls = mutableListOf<Pair<Long, GeoCoordinate?>>()
    var nextAssetId: String = "mirrored-asset-1"
    var nextFailure: Throwable? = null
    var nextThrown: Throwable? = null

    override suspend fun saveCameraPhoto(
        jpegBytes: ByteArray,
        capturedAtEpochMillis: Long,
        coordinate: GeoCoordinate?
    ): Result<String> {
        savedCalls.add(capturedAtEpochMillis to coordinate)
        nextThrown?.let {
            nextThrown = null
            throw it
        }
        val failure = nextFailure?.also { nextFailure = null }
        return if (failure != null) Result.failure(failure) else Result.success(nextAssetId)
    }
}

internal class SuspendingPhotoLibraryMirror : PhotoLibraryMirror {
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Result<String>>()

    override suspend fun saveCameraPhoto(
        jpegBytes: ByteArray,
        capturedAtEpochMillis: Long,
        coordinate: GeoCoordinate?
    ): Result<String> {
        entered.complete(Unit)
        return release.await()
    }
}

internal class ZeroRowLinkHikePhotoDao(private val delegate: HikePhotoDao) : HikePhotoDao by delegate {
    @Suppress("LongParameterList")
    override suspend fun linkMirroredAsset(
        hikeId: String,
        photoId: String,
        assetLocalIdentifier: String,
        placeId: String?,
        latitude: Double?,
        longitude: Double?,
        matchEvidenceId: String?,
        sentToCommunityAtEpochMillis: Long?
    ): Int = 0
}

/** Runs [beforeLink] just before the mirrored-asset link statement, inside the link transaction. */
internal class BeforeLinkHikePhotoDao(private val delegate: HikePhotoDao, private val beforeLink: () -> Unit) :
    HikePhotoDao by delegate {
    @Suppress("LongParameterList")
    override suspend fun linkMirroredAsset(
        hikeId: String,
        photoId: String,
        assetLocalIdentifier: String,
        placeId: String?,
        latitude: Double?,
        longitude: Double?,
        matchEvidenceId: String?,
        sentToCommunityAtEpochMillis: Long?
    ): Int {
        beforeLink()
        return delegate.linkMirroredAsset(
            hikeId,
            photoId,
            assetLocalIdentifier,
            placeId,
            latitude,
            longitude,
            matchEvidenceId,
            sentToCommunityAtEpochMillis
        )
    }
}

/**
 * Once [armed], holds the first asset lookup made outside any transaction after it has read its
 * row, until [resume] completes: the window in which another writer can change who owns the asset.
 */
internal class PausingAssetLookupHikePhotoDao(
    private val delegate: HikePhotoDao,
    private val database: OpenHikesDatabase
) : HikePhotoDao by delegate {
    var armed = false
    val paused = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()

    override suspend fun findByHikeAndAssetId(hikeId: String, assetLocalIdentifier: String): HikePhotoEntity? {
        val found = delegate.findByHikeAndAssetId(hikeId, assetLocalIdentifier)
        if (armed && !database.inTransaction()) {
            armed = false
            paused.complete(Unit)
            resume.await()
        }
        return found
    }
}

@Suppress("LongParameterList")
internal fun createTestHikeRepository(
    context: Context,
    portableDb: OpenHikesDatabase,
    localDb: OpenHikesLocalDatabase,
    photoStore: HikePhotoStore,
    dispatcher: CoroutineDispatcher,
    mirror: PhotoLibraryMirror = TestPhotoLibraryMirror(),
    photoFileIo: PhotoFileIo = TestPhotoFileIo(),
    clock: TestClock = TestClock(1_780_000_000_000L),
    cameraCaptureTempStore: CameraCaptureTempStore? = null,
    hikePhotoDaoOverride: HikePhotoDao? = null
): OfflineFirstHikeRepository = OfflineFirstHikeRepository(
    context = context,
    database = portableDb,
    hikeDao = portableDb.hikeDao(),
    trailPointDao = portableDb.trailPointDao(),
    hikePhotoDao = hikePhotoDaoOverride ?: portableDb.hikePhotoDao(),
    hikeWalkDao = portableDb.hikeWalkDao(),
    hikeLocalStateDao = localDb.hikeLocalStateDao(),
    photoStore = photoStore,
    photoLibraryMirror = mirror,
    photoFileIo = photoFileIo,
    commonsPhotoSource = FakeCommonsPhotoSource(),
    communityStagingManager = createTestStagingManager(dispatcher, context),
    gpxFileSource = object : GpxFileSource {
        override suspend fun read(uriString: String): GpxFilePayload? = null
    },
    gpxFileSink = object : GpxFileSink {
        override suspend fun write(uriString: String, xml: String): Result<Unit> = Result.success(Unit)
    },
    bundledGpxFixtureSource = object : BundledGpxFixtureSource {
        override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
    },
    launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
    clock = clock,
    ioDispatcher = dispatcher,
    defaultDispatcher = dispatcher,
    cameraCaptureTempStore = cameraCaptureTempStore ?: CameraCaptureTempStore(
        rootDir = File(context.cacheDir, CameraCaptureTempStore.DIRECTORY_NAME),
        clock = clock,
        ioDispatcher = dispatcher
    )
)

internal class DelayedMirrorRaceHarness(
    private val context: Context,
    private val dispatcher: CoroutineDispatcher,
    private val localDb: OpenHikesLocalDatabase,
    val photosDir: File,
    private val clock: TestClock = TestClock(1_780_000_000_000L)
) {
    private val dbDir = File(context.cacheDir, "photo_race_db_${UUID.randomUUID()}").apply { mkdirs() }
    private val dbFile = File(dbDir, "portable.db")
    val spot = GeoCoordinate(47.7185, 12.8318)

    fun openDb(): OpenHikesDatabase = Room.databaseBuilder(context, OpenHikesDatabase::class.java, dbFile.absolutePath)
        .allowMainThreadQueries()
        .build()

    fun createRepo(
        db: OpenHikesDatabase,
        mirror: PhotoLibraryMirror,
        hikePhotoDaoOverride: HikePhotoDao? = null
    ): OfflineFirstHikeRepository = createTestHikeRepository(
        context = context,
        portableDb = db,
        localDb = localDb,
        photoStore = DiskHikePhotoStore(rootDir = photosDir, ioDispatcher = dispatcher, defaultDispatcher = dispatcher),
        dispatcher = dispatcher,
        mirror = mirror,
        clock = clock,
        hikePhotoDaoOverride = hikePhotoDaoOverride
    )

    suspend fun importFixtureHike(repo: OfflineFirstHikeRepository, placeIds: List<String> = emptyList()): HikeId {
        val result = repo.importGpxBytes(
            bytes = TestFixtures.thumseeLoopFastGpxBytes(),
            fileName = "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx"
        ) as GpxImportResult.Success
        val hikeId = result.importedHikes.first().id
        for (placeId in placeIds) {
            repo.addPlace(hikeId, TrailPoint(id = placeId, hikeId = hikeId, coordinate = spot, name = placeId))
                .getOrThrow()
        }
        return hikeId
    }

    @Suppress("LongParameterList")
    suspend fun runDelayedCapture(
        scope: CoroutineScope,
        db: OpenHikesDatabase,
        repo: OfflineFirstHikeRepository,
        mirror: SuspendingPhotoLibraryMirror,
        hikeId: HikeId,
        jpeg: ByteArray,
        placeId: String?,
        assetId: String,
        whileMirroring: suspend (committedA: HikePhoto) -> HikePhoto
    ): DelayedCaptureOutcome {
        val knownIds = db.hikePhotoDao().getByHikeId(hikeId.value).mapTo(HashSet()) { it.id }
        val captureJob = scope.async {
            repo.addCameraPhoto(hikeId, jpeg, 1_780_000_100_000L, spot, placeId, saveToSystemLibrary = true)
        }
        mirror.entered.await()
        val committedA = db.hikePhotoDao().getByHikeId(hikeId.value).first { it.id !in knownIds }.toDomain()
        val duplicateB = whileMirroring(committedA)
        mirror.release.complete(Result.success(assetId))
        return DelayedCaptureOutcome(
            captureResult = captureJob.await(),
            committedA = committedA,
            duplicateB = duplicateB
        )
    }

    @Suppress("LongParameterList")
    suspend fun runScenario(
        scope: CoroutineScope,
        placeIds: List<String> = emptyList(),
        jpegSeed: Int,
        capturePlaceId: String?,
        assetId: String,
        useZeroRowLinkDao: Boolean = false,
        dropFailLinkTrigger: Boolean = false,
        whileMirroring: suspend DelayedMirrorContext.() -> HikePhoto
    ): DelayedMirrorScenarioResult {
        val mirror = SuspendingPhotoLibraryMirror()
        val db = openDb()
        val daoOverride = if (useZeroRowLinkDao) ZeroRowLinkHikePhotoDao(db.hikePhotoDao()) else null
        val repo = createRepo(db, mirror, hikePhotoDaoOverride = daoOverride)
        val hikeId = importFixtureHike(repo, placeIds = placeIds)
        val jpeg = SeededPhotoGenerator.generateJpeg(jpegSeed)
        val out = try {
            runDelayedCapture(scope, db, repo, mirror, hikeId, jpeg, capturePlaceId, assetId) { committedA ->
                DelayedMirrorContext(db, repo, hikeId, committedA, jpeg, spot).whileMirroring()
            }
        } finally {
            if (dropFailLinkTrigger) db.dropFailLinkTrigger()
            db.close()
        }
        return DelayedMirrorScenarioResult(
            captureResult = out.captureResult,
            committedA = out.committedA,
            duplicateB = out.duplicateB,
            persisted = reopenPhotos(hikeId),
            hasOriginalA = hasOriginal(out.committedA),
            hasOriginalB = hasOriginal(out.duplicateB)
        )
    }

    suspend fun reopenPhotos(hikeId: HikeId): Map<String, HikePhoto> {
        val reopened = openDb()
        return try {
            reopened.hikePhotoDao().getByHikeId(hikeId.value).associate { it.id to it.toDomain() }
        } finally {
            reopened.close()
        }
    }

    fun hasOriginal(photo: HikePhoto): Boolean = File(photosDir, photo.fileName).exists()

    fun cleanup() {
        dbDir.deleteRecursively()
        photosDir.deleteRecursively()
    }
}

internal data class DelayedCaptureOutcome(
    val captureResult: Result<HikePhoto>,
    val committedA: HikePhoto,
    val duplicateB: HikePhoto
)

internal class DelayedMirrorContext(
    val db: OpenHikesDatabase,
    val repo: OfflineFirstHikeRepository,
    val hikeId: HikeId,
    val committedA: HikePhoto,
    val jpeg: ByteArray,
    val spot: GeoCoordinate
)

internal data class DelayedMirrorScenarioResult(
    val captureResult: Result<HikePhoto>,
    val committedA: HikePhoto,
    val duplicateB: HikePhoto,
    val persisted: Map<String, HikePhoto>,
    val hasOriginalA: Boolean,
    val hasOriginalB: Boolean
)

internal suspend fun assertRejectsTooLarge(
    repo: OfflineFirstHikeRepository,
    hikeId: HikeId,
    uri: String,
    includeInMemory: Boolean
) {
    assertThat(repo.prepareHikeArchiveFileName(hikeId).exceptionOrNull())
        .isInstanceOf(HikeArchiveTooLargeException::class.java)
    assertThat(repo.exportHikeArchiveToUri(hikeId, uri).exceptionOrNull())
        .isInstanceOf(HikeArchiveTooLargeException::class.java)
    if (includeInMemory) {
        assertThat(repo.exportHikeArchive(hikeId).exceptionOrNull())
            .isInstanceOf(HikeArchiveTooLargeException::class.java)
    }
    assertThat(repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).exceptionOrNull())
        .isInstanceOf(HikeArchiveTooLargeException::class.java)
}

internal fun uncompressedArchiveBytes(zipBytes: ByteArray): Long {
    var total = 0L
    ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null) {
            total += zis.readBytes().size.toLong()
            entry = zis.nextEntry
        }
    }
    return total
}

internal fun createSizedJpeg(width: Int, height: Int): ByteArray {
    val bitmap = createBitmap(width, height)
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
    bitmap.recycle()
    return out.toByteArray()
}

internal suspend fun importFixtureHike(repo: OfflineFirstHikeRepository): HikeId {
    val result = repo.importGpxBytes(
        bytes = TestFixtures.thumseeLoopFastGpxBytes(),
        fileName = "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx"
    ) as GpxImportResult.Success
    return result.importedHikes.first().id
}

internal fun OpenHikesDatabase.installFailLinkTrigger() {
    openHelper.writableDatabase.execSQL(
        "CREATE TRIGGER fail_link BEFORE UPDATE OF asset_local_identifier ON hike_photos " +
            "BEGIN SELECT RAISE(ABORT, 'Simulated link failure'); END"
    )
}

internal fun OpenHikesDatabase.dropFailLinkTrigger() {
    openHelper.writableDatabase.execSQL("DROP TRIGGER fail_link")
}

internal fun DelayedMirrorRaceHarness.assertPersistedOnly(
    res: DelayedMirrorScenarioResult,
    surviving: HikePhoto,
    expectedPlaceId: String?
) {
    assertThat(res.captureResult.isSuccess).isTrue()
    assertThat(res.persisted.keys).containsExactly(surviving.id)
    assertThat(res.persisted[surviving.id]?.placeId).isEqualTo(expectedPlaceId)
    val expectedA = surviving.id == res.committedA.id
    assertThat(res.hasOriginalA).isEqualTo(expectedA)
    assertThat(res.hasOriginalB).isEqualTo(!expectedA)
}

internal fun assertRolledBackBothPhotos(res: DelayedMirrorScenarioResult, expectedAssetId: String) {
    assertThat(res.captureResult.isSuccess).isTrue()
    assertThat(res.persisted.keys).containsExactly(res.committedA.id, res.duplicateB.id)
    assertThat(res.persisted[res.committedA.id]?.assetLocalIdentifier).isNull()
    assertThat(res.persisted[res.duplicateB.id]?.assetLocalIdentifier).isEqualTo(expectedAssetId)
    assertThat(res.hasOriginalA && res.hasOriginalB).isTrue()
}

internal suspend fun assertDelayedMirrorCancelsCleanly(
    scope: CoroutineScope,
    repo: OfflineFirstHikeRepository,
    mirror: SuspendingPhotoLibraryMirror
) {
    val hikeId = importFixtureHike(repo)
    val jpeg = SeededPhotoGenerator.generateJpeg(7)
    var cancelled = false
    val job = scope.async {
        runCatching { repo.addCameraPhoto(hikeId, jpeg, saveToSystemLibrary = true) }
            .onFailure {
                if (it is CancellationException) {
                    cancelled = true
                    throw it
                }
            }
    }
    mirror.entered.await()
    job.cancel()
    job.join()
    assertThat(job.isCancelled && cancelled).isTrue()
}

internal suspend fun withDelayedMirrorRaceHarness(
    dispatcher: CoroutineDispatcher,
    localDb: OpenHikesLocalDatabase,
    block: suspend (DelayedMirrorRaceHarness) -> Unit
) {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dir = File(context.cacheDir, "race_photos_${UUID.randomUUID()}").apply { mkdirs() }
    val harness = DelayedMirrorRaceHarness(context, dispatcher, localDb, dir)
    try {
        block(harness)
    } finally {
        harness.cleanup()
    }
}

internal class TestPhotoFileIo : PhotoFileIo {
    val pickedByUri = HashMap<String, PickedImagePayload>()
    val writtenArchiveByUri = HashMap<String, ByteArray>()
    val deletedUris = mutableListOf<String>()

    override suspend fun readPickedUri(uriString: String): PickedImagePayload? = pickedByUri[uriString]

    override suspend fun copyPickedUriToFile(uriString: String, destination: File): PickedImageFileResult? {
        val payload = pickedByUri[uriString]?.takeIf { it.bytes.size in 1..AndroidPhotoFileIo.MAX_IMAGE_BYTES }
            ?: return null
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
