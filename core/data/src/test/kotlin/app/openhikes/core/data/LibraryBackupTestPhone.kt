package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/** Asserts a fresh install restored [hikeId]'s portable rows exactly as the source phone holds them. */
internal suspend fun assertSamePortableRows(source: BackupTestPhone, fresh: BackupTestPhone, hikeId: String) {
    val sourceDao = source.db.hikeDao()
    val freshDao = fresh.db.hikeDao()
    fun decode(chunks: List<ByteArray>) = RouteBlobCodec.decodeChunks(chunks)
    assertThat(decode(freshDao.getRouteChunks(hikeId).map { it.chunkBlob }))
        .isEqualTo(decode(sourceDao.getRouteChunks(hikeId).map { it.chunkBlob }))
    assertThat(decode(freshDao.getOriginalRouteChunks(hikeId).map { it.chunkBlob }))
        .isEqualTo(decode(sourceDao.getOriginalRouteChunks(hikeId).map { it.chunkBlob }))
    assertThat(decode(freshDao.getRawRouteChunks(hikeId).map { it.chunkBlob }))
        .isEqualTo(decode(sourceDao.getRawRouteChunks(hikeId).map { it.chunkBlob }))
    assertThat(
        fresh.db.trailPointDao().getByHikeId(hikeId)
    ).isEqualTo(source.db.trailPointDao().getByHikeId(hikeId))
    assertThat(fresh.db.hikeWalkDao().getByHikeId(hikeId)).isEqualTo(source.db.hikeWalkDao().getByHikeId(hikeId))
    assertThat(fresh.db.hikePhotoDao().getByHikeId(hikeId))
        .isEqualTo(source.db.hikePhotoDao().getByHikeId(hikeId).map { it.copy(assetLocalIdentifier = null) })
    assertThat(fresh.db.hikePhotoDao().getPendingCommonsPhotos(hikeId))
        .isEqualTo(source.db.hikePhotoDao().getPendingCommonsPhotos(hikeId))
    assertThat(decodeRouteEdit(freshDao.getHikeById(hikeId)?.routeEditJson))
        .isEqualTo(decodeRouteEdit(sourceDao.getHikeById(hikeId)?.routeEditJson))
}

/** One simulated install: its own portable and local databases and photo folder. */
internal class BackupTestPhone(
    context: Context,
    dispatcher: CoroutineDispatcher,
    fileIo: LibraryArchiveFileIo,
    applicationScope: CoroutineScope,
    libraryStorage: LibraryStorage
) {
    val db: OpenHikesDatabase = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val localDb: OpenHikesLocalDatabase = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val photosDir: File
    val photoStore: HikePhotoStore
    private val clock = TestClock(1_780_000_000_000L)

    init {
        val (dir, store) = createTestPhotoStore(dispatcher, context)
        photosDir = dir
        photoStore = store
    }

    val repository = OfflineFirstHikeRepository(
        context = context,
        database = db,
        hikeDao = db.hikeDao(),
        trailPointDao = db.trailPointDao(),
        hikePhotoDao = db.hikePhotoDao(),
        hikeWalkDao = db.hikeWalkDao(),
        hikeLocalStateDao = localDb.hikeLocalStateDao(),
        photoStore = photoStore,
        photoLibraryMirror = TestPhotoLibraryMirror(),
        photoFileIo = TestPhotoFileIo(),
        commonsPhotoSource = FakeCommonsPhotoSource(),
        communityStagingManager = createTestStagingManager(dispatcher),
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
        defaultDispatcher = dispatcher
    )

    val backup = DefaultLibraryBackupRepository(
        context = context,
        database = db,
        hikeDao = db.hikeDao(),
        trailPointDao = db.trailPointDao(),
        hikeWalkDao = db.hikeWalkDao(),
        hikePhotoDao = db.hikePhotoDao(),
        hikeLocalStateDao = localDb.hikeLocalStateDao(),
        photoStore = photoStore,
        fileIo = fileIo,
        clock = clock,
        applicationScope = applicationScope,
        ioDispatcher = dispatcher,
        defaultDispatcher = dispatcher,
        libraryStorage = libraryStorage
    )

    fun close() {
        db.close()
        localDb.close()
        photosDir.deleteRecursively()
    }
}

/** Documents picked in the system file picker, held in memory; a write persists what it wrote so far. */
internal class InMemoryLibraryArchiveFileIo : LibraryArchiveFileIo {
    val documents = LinkedHashMap<String, ByteArray>()
    val deleted = mutableListOf<String>()
    val opened = mutableListOf<String>()
    var failWritesAfterBytes: Int? = null
    var onWriteOpen: (suspend () -> Unit)? = null

    override suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T {
        opened.add(uriString)
        onWriteOpen?.invoke()
        val sink = ByteArrayOutputStream()
        try {
            return block(FailingOutputStream(sink, failWritesAfterBytes))
        } finally {
            documents[uriString] = sink.toByteArray()
        }
    }

    override suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T {
        val bytes = documents[uriString] ?: throw FileNotFoundException(uriString)
        return block(ByteArrayInputStream(bytes))
    }

    override suspend fun delete(uriString: String) {
        deleted.add(uriString)
        documents.remove(uriString)
    }

    override suspend fun deleteIfEmpty(uriString: String) {
        if (documents[uriString]?.isEmpty() == true) delete(uriString)
    }
}

private class FailingOutputStream(output: OutputStream, private val failAfterBytes: Int?) :
    FilterOutputStream(output) {
    private var written = 0

    override fun write(b: Int) {
        written += 1
        if (failAfterBytes != null && written > failAfterBytes) throw IOException("Disk full")
        out.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        for (index in off until off + len) write(b[index].toInt())
    }
}
