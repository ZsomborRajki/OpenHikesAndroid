package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import androidx.room.Room
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.data.PickedArchiveDocument.Contents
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
    clock: TestClock = TestClock(1_780_000_000_000L)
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

    /** A cloud provider that goes back to what a document held when a write to it fails. */
    var dropsFailedWrites = false

    /** While set, Android ends the process there. */
    var processEnd: ProcessEnd? = null

    /** Documents their provider lets nobody delete, those it does not show, and those it lists with an old size. */
    val undeletable = mutableSetOf<String>()
    val unreadable = mutableSetOf<String>()
    val listedWithOldSize = mutableSetOf<String>()

    /** What documents were renamed to, and those whose provider answers nothing until told to. */
    val renamed = mutableMapOf<String, String>()
    val stalled = mutableMapOf<String, CompletableDeferred<Unit>>()
    val accessKept = mutableSetOf<String>()

    /** Documents opened to see what they hold, and what another app does right after a look. */
    val lookedInside = mutableListOf<String>()
    var onLooked: () -> Unit = {}

    override suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T {
        opened.add(uriString)
        onWriteOpen?.invoke()
        endAt(ProcessEnd.Moment.OPENING)
        if (processEnd?.moment == ProcessEnd.Moment.OPENED) documents[uriString] = ByteArray(0)
        endAt(ProcessEnd.Moment.OPENED)
        processEnd?.let { end ->
            documents[uriString] = end.write(block)
            endAt(end.moment)
        }
        val sink = ByteArrayOutputStream()
        val before = documents[uriString]
        var failed = true
        try {
            return block(FailingOutputStream(sink, failWritesAfterBytes)).also { failed = false }
        } finally {
            documents[uriString] = if (failed && dropsFailedWrites && before != null) before else sink.toByteArray()
        }
    }

    override suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T {
        endAt(ProcessEnd.Moment.READING)
        val bytes = documents[uriString] ?: throw FileNotFoundException(uriString)
        return block(ByteArrayInputStream(bytes))
    }

    override suspend fun describe(uriString: String, bySize: Boolean): PickedArchiveDocument {
        endAt(ProcessEnd.Moment.ASKING)
        stalled[uriString]?.await()
        val bytes = documents[uriString]
        if (uriString in unreadable || (bytes == null && uriString in deleted)) {
            return PickedArchiveDocument(name = null, contents = Contents.UNKNOWN)
        }
        // One not here yet counts as empty: the save dialog makes the document it hands over.
        val isListedAsHolding = uriString in listedWithOldSize || (bytes != null && bytes.isNotEmpty())
        if (!bySize || !isListedAsHolding) lookedInside.add(uriString)
        val holdsSomething = if (bySize) isListedAsHolding else bytes != null && bytes.isNotEmpty()
        onLooked()
        return PickedArchiveDocument(
            name = renamed[uriString] ?: Uri.decode(uriString).substringAfterLast('/'),
            contents = if (holdsSomething) Contents.SOMETHING else Contents.NOTHING
        )
    }

    override suspend fun keepAccess(uriString: String) {
        accessKept.add(uriString)
    }

    override suspend fun releaseAccess() = accessKept.clear()

    override suspend fun delete(uriString: String): Boolean {
        stalled[uriString]?.await()
        if (uriString in undeletable) return false
        deleted.add(uriString)
        return documents.remove(uriString) != null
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
