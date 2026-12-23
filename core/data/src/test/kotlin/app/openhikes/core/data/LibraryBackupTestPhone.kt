package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveReader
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation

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
    libraryStorage: LibraryStorage,
    private val clock: TestClock = TestClock(1_780_000_000_000L)
) {
    val db: OpenHikesDatabase = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val localDb: OpenHikesLocalDatabase = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val photosDir: File
    val photoStore: HikePhotoStore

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

    /** While set, Android ends the process during a write. */
    var processEnd: ProcessEnd? = null

    /** Documents their provider lets nobody delete, and those it lets nobody read. */
    val undeletable = mutableSetOf<String>()
    val unreadable = mutableSetOf<String>()
    val accessKept = mutableSetOf<String>()

    override suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T {
        opened.add(uriString)
        onWriteOpen?.invoke()
        val sink = ByteArrayOutputStream()
        processEnd?.let { end ->
            if (end.afterBytes != null) {
                block(sink)
                documents[uriString] = sink.toByteArray().copyOf(minOf(end.afterBytes, sink.size()))
            }
            end.reached.complete(Unit)
            awaitCancellation()
        }
        try {
            return block(FailingOutputStream(sink, failWritesAfterBytes))
        } finally {
            documents[uriString] = sink.toByteArray()
        }
    }

    override suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T {
        processEnd?.let { end ->
            end.reached.complete(Unit)
            awaitCancellation()
        }
        val bytes = documents[uriString] ?: throw FileNotFoundException(uriString)
        return block(ByteArrayInputStream(bytes))
    }

    override suspend fun describe(uriString: String) = PickedArchiveDocument(
        name = uriString.substringAfterLast('/'),
        holdsContents = documents[uriString]?.isNotEmpty() == true
    )

    override suspend fun wholeBackup(uriString: String): Result<LibraryArchiveManifest?> = runCatching {
        if (uriString in unreadable) throw IOException("Offline")
        read(uriString) { LibraryArchiveReader.readWholeManifest(it) }
    }

    override suspend fun keepAccess(uriString: String) {
        accessKept.add(uriString)
    }

    override suspend fun releaseAccess(uriString: String) {
        accessKept.remove(uriString)
    }

    override suspend fun delete(uriString: String): Boolean {
        if (uriString in undeletable) return false
        deleted.add(uriString)
        return documents.remove(uriString) != null
    }

    override suspend fun deleteIfEmpty(uriString: String): Boolean =
        documents[uriString]?.isEmpty() == true && delete(uriString)
}

/**
 * Android ending the process during a write or read: once the document holds [afterBytes] bytes of the new
 * backup, or just before it is opened when `null`. The write never returns, so nothing after it runs.
 */
internal class ProcessEnd(val afterBytes: Int?) {
    val reached = CompletableDeferred<Unit>()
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
