package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import androidx.room.Room
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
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
import kotlinx.coroutines.flow.first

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
    clock: TestClock = TestClock(1_780_000_000_000L),
    wrapPhotoStore: (HikePhotoStore) -> HikePhotoStore = { it }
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
        photoStore = wrapPhotoStore(store)
    }

    private val routeCommits = TrailRouteCommits()
    val repository = OfflineFirstHikeRepository(
        context = context,
        database = db,
        routeCommits = routeCommits,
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
        routeCommits = routeCommits,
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

/** The outcome of the operation just started, once it has one. */
internal suspend fun LibraryBackupRepository.finishedOutcome(): LibraryBackupOutcome =
    (state.first { it is LibraryBackupState.Finished } as LibraryBackupState.Finished).outcome

/** Documents picked in the system file picker, held in memory; a write persists what it wrote so far. */
internal class InMemoryLibraryArchiveFileIo : LibraryArchiveFileIo {
    val documents = LinkedHashMap<String, ByteArray>()
    val deleted = mutableListOf<String>()
    val opened = mutableListOf<String>()
    var failWritesAfterBytes: Int? = null
    var onWriteOpen: (suspend () -> Unit)? = null

    /** While set, Android ends the process there. */
    var processEnd: ProcessEnd? = null

    /** Documents their provider does not show. */
    val unreadable = mutableSetOf<String>()

    override suspend fun <T> write(
        uriString: String,
        listedEmpty: Boolean,
        onCleanupAllowed: (Boolean) -> Unit,
        block: suspend (OutputStream) -> T
    ): T {
        opened.add(uriString)
        endAt(ProcessEnd.Moment.OPENING)
        if (processEnd?.moment == ProcessEnd.Moment.OPENED) documents[uriString] = ByteArray(0)
        endAt(ProcessEnd.Moment.OPENED)
        processEnd?.let { end ->
            documents[uriString] = end.write(block)
            endAt(end.moment)
        }
        onWriteOpen?.invoke()
        onCleanupAllowed(true)
        val sink = ByteArrayOutputStream()
        try {
            return block(FailingOutputStream(sink, failWritesAfterBytes))
        } finally {
            documents[uriString] = sink.toByteArray()
        }
    }

    override suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T {
        endAt(ProcessEnd.Moment.READING)
        val bytes = documents[uriString] ?: throw FileNotFoundException(uriString)
        return block(ByteArrayInputStream(bytes))
    }

    override suspend fun describe(uriString: String): PickedArchiveDocument {
        endAt(ProcessEnd.Moment.ASKING)
        if (uriString in unreadable) return PickedArchiveDocument(name = null, holdsSomething = null)
        return PickedArchiveDocument(
            name = Uri.decode(uriString).substringAfterLast('/'),
            // One not here yet counts as empty: the save dialog makes the document it hands over.
            holdsSomething = documents[uriString]?.isNotEmpty() == true
        )
    }

    override suspend fun delete(uriString: String) {
        deleted.add(uriString)
        documents.remove(uriString)
    }

    private suspend fun endAt(moment: ProcessEnd.Moment) {
        processEnd?.takeIf { it.moment == moment }?.let { end ->
            end.reached.complete(Unit)
            awaitCancellation()
        }
    }
}

/**
 * Android ending the process at [moment], after which nothing of it runs: for a write, once the
 * document holds [bytes] bytes.
 */
internal class ProcessEnd(val moment: Moment, private val bytes: Int = 0) {
    enum class Moment {
        /** Its provider has not said yet what the picked document holds. */
        ASKING,

        /** The document is about to be opened for writing. */
        OPENING,

        /** The document has been opened, which emptied it. */
        OPENED,
        WRITING,
        READING
    }

    val reached = CompletableDeferred<Unit>()

    suspend fun write(block: suspend (OutputStream) -> Any?): ByteArray {
        val sink = ByteArrayOutputStream()
        block(sink)
        return sink.toByteArray().copyOf(bytes)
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
