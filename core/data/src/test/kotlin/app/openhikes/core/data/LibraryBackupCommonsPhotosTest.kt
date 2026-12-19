package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryBackupCommonsPhotosTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val phones = mutableListOf<Phone>()
    private val fileIo = InMemoryArchiveIo()

    @After
    fun tearDown() {
        phones.forEach(Phone::close)
    }

    @Test
    fun commonsPhotosAskedRoundTripsAcrossBackupAndRestoreIntoAFreshLibrary() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val emptySearchId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Empty.gpx")
        val deletedPhotoId = importFixture(source.repository, TestFixtures.thumseeLoopPlacesGpxBytes(), "Deleted.gpx")
        val offlineId = importFixture(source.repository, TestFixtures.thumseeWalkThenDriveGpxBytes(), "Offline.gpx")

        val stagedFile = File(source.photosDir, "staged-commons.jpg").apply {
            writeBytes(SeededPhotoGenerator.generateJpeg(9))
        }
        val samplePhoto = CommunityTestFixtures.sampleCommonsPhotos(localFilePath = stagedFile.absolutePath).first()

        val sourceCommons = FakeCommonsPhotoSource().apply { trailPhotos = emptyList() }
        val sourceSearch = source.commonsPhotoSearch(sourceCommons, dispatcher)
        assertThat(reopenForCommons(source, emptySearchId, sourceSearch, isEnabled = true)).isTrue()

        sourceCommons.trailPhotos = listOf(samplePhoto)
        assertThat(reopenForCommons(source, deletedPhotoId, sourceSearch, isEnabled = true)).isTrue()
        val landedPhoto = source.repository.observeHike(deletedPhotoId).first()!!.photos.single()
        source.repository.removePhoto(deletedPhotoId, landedPhoto.id).getOrThrow()

        sourceCommons.answersRoutes = false
        assertThat(reopenForCommons(source, offlineId, sourceSearch, isEnabled = true)).isFalse()

        assertThat(source.backup.backUp(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 0)
        )

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 3, alreadyPresentCount = 0, unreadableCount = 0)
        )

        val freshStaged = File(fresh.photosDir, "fresh-commons.jpg").apply {
            writeBytes(SeededPhotoGenerator.generateJpeg(10))
        }
        val freshPhoto = CommunityTestFixtures.sampleCommonsPhotos(localFilePath = freshStaged.absolutePath).first()
        val freshCommons = FakeCommonsPhotoSource().apply { trailPhotos = listOf(freshPhoto) }
        var switchOn = true
        val freshSearch = fresh.commonsPhotoSearch(freshCommons, dispatcher) { switchOn }

        val restoredEmpty = fresh.repository.observeHike(emptySearchId).first()!!
        val restoredDeleted = fresh.repository.observeHike(deletedPhotoId).first()!!
        val restoredOffline = fresh.repository.observeHike(offlineId).first()!!
        assertThat(restoredEmpty.commonsPhotosAsked).isTrue()
        assertThat(restoredEmpty.photos).isEmpty()
        assertThat(restoredDeleted.commonsPhotosAsked).isTrue()
        assertThat(restoredDeleted.photos).isEmpty()
        assertThat(restoredOffline.commonsPhotosAsked).isFalse()
        assertThat(restoredOffline.photos).isEmpty()

        // Completed empty search and deleted last photo never re-query Commons on reopen.
        assertThat(reopenForCommons(fresh, emptySearchId, freshSearch, isEnabled = true)).isNull()
        assertThat(reopenForCommons(fresh, deletedPhotoId, freshSearch, isEnabled = true)).isNull()
        assertThat(freshCommons.trailRequests).isEmpty()

        // Switch off prevents all requests even for an unanswered offline hike.
        switchOn = false
        assertThat(reopenForCommons(fresh, offlineId, freshSearch, isEnabled = false)).isNull()
        assertThat(freshCommons.trailRequests).isEmpty()
        assertThat(fresh.repository.observeHike(offlineId).first()!!.commonsPhotosAsked).isFalse()

        // Switch back on makes the unanswered offline hike eligible again.
        switchOn = true
        assertThat(reopenForCommons(fresh, offlineId, freshSearch, isEnabled = true)).isTrue()
        assertThat(freshCommons.trailRequests).hasSize(1)
        val answeredOffline = fresh.repository.observeHike(offlineId).first()!!
        assertThat(answeredOffline.commonsPhotosAsked).isTrue()
        assertThat(answeredOffline.photos).hasSize(1)
    }

    @Test
    fun olderArchiveWithoutCommonsPhotosAskedDefaultsToUnansweredAndLeavesLocalHikesUntouched() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val localId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Local.gpx")
        val sourceCommons = FakeCommonsPhotoSource().apply { trailPhotos = emptyList() }
        val sourceSearch = source.commonsPhotoSearch(sourceCommons, dispatcher)
        assertThat(reopenForCommons(source, localId, sourceSearch, isEnabled = true)).isTrue()
        assertThat(source.backup.backUp(FIRST_BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.BackedUp::class.java)

        val olderId = importFixture(source.repository, TestFixtures.thumseeLoopPlacesGpxBytes(), "Older.gpx")
        assertThat(source.backup.backUp(BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.BackedUp::class.java)
        fileIo.documents[BACKUP_URI] = stripCommonsPhotosAsked(fileIo.documents.getValue(BACKUP_URI))

        val fresh = newPhone(dispatcher)
        fresh.backup.restore(FIRST_BACKUP_URI)
        assertThat(fresh.repository.observeHike(localId).first()!!.commonsPhotosAsked).isTrue()

        val restored = fresh.backup.restore(BACKUP_URI)

        assertThat(restored).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 1, unreadableCount = 0)
        )
        assertThat(fresh.repository.observeHike(localId).first()!!.commonsPhotosAsked).isTrue()
        val olderHike = fresh.repository.observeHike(olderId).first()!!
        assertThat(olderHike.commonsPhotosAsked).isFalse()
        assertThat(HikeCommonsPhotos.isOwed(olderHike)).isTrue()
    }

    private suspend fun reopenForCommons(
        phone: Phone,
        hikeId: HikeId,
        search: HikeCommonsPhotoSearch,
        isEnabled: Boolean
    ): Boolean? {
        val hike = phone.repository.observeHike(hikeId).first()!!
        return if (isEnabled && HikeCommonsPhotos.isOwed(hike) && search.isAvailable) {
            search.search(hike.id, hike.route) { isEnabled }
        } else {
            null
        }
    }

    private fun stripCommonsPhotosAsked(zipBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val bytes = input.readAllBytes()
                    val rewritten = if (entry.name.endsWith("/hike.json")) {
                        bytes.toString(Charsets.UTF_8)
                            .replace(Regex(""""commonsPhotosAsked"\s*:\s*(true|false)\s*,?"""), "")
                            .replace(Regex(",\\s*}"), "}")
                            .toByteArray(Charsets.UTF_8)
                    } else {
                        bytes
                    }
                    zip.putNextEntry(ZipEntry(entry.name))
                    zip.write(rewritten)
                    zip.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }

    private suspend fun importFixture(repository: OfflineFirstHikeRepository, bytes: ByteArray, name: String): HikeId =
        (repository.importGpxBytes(bytes, name) as GpxImportResult.Success).importedHikes.single().id

    private fun TestScope.newPhone(dispatcher: CoroutineDispatcher): Phone =
        Phone(context, dispatcher, fileIo, backgroundScope).also(phones::add)

    private class Phone(
        context: Context,
        dispatcher: CoroutineDispatcher,
        fileIo: LibraryArchiveFileIo,
        applicationScope: CoroutineScope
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
            libraryStorage = LibraryStorage.Durable
        )

        fun commonsPhotoSearch(
            source: FakeCommonsPhotoSource,
            dispatcher: CoroutineDispatcher,
            consent: () -> Boolean = { true }
        ): HikeCommonsPhotoSearch = DefaultHikeCommonsPhotoSearch(
            source = source,
            store = HikeCommonsPhotoStore(
                database = db,
                hikeDao = db.hikeDao(),
                hikePhotoDao = db.hikePhotoDao(),
                photoStore = photoStore,
                clock = clock,
                ioDispatcher = dispatcher
            ),
            stagingManager = createTestStagingManager(dispatcher),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            consent = { consent() },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        fun close() {
            db.close()
            localDb.close()
            photosDir.deleteRecursively()
        }
    }

    private class InMemoryArchiveIo : LibraryArchiveFileIo {
        val documents = LinkedHashMap<String, ByteArray>()

        override suspend fun <T> write(uriString: String, block: suspend (OutputStream) -> T): T {
            val sink = ByteArrayOutputStream()
            try {
                return block(sink)
            } finally {
                documents[uriString] = sink.toByteArray()
            }
        }

        override suspend fun <T> read(uriString: String, block: suspend (InputStream) -> T): T {
            val bytes = documents[uriString] ?: throw FileNotFoundException(uriString)
            return block(ByteArrayInputStream(bytes))
        }

        override suspend fun delete(uriString: String) {
            documents.remove(uriString)
        }

        override suspend fun deleteIfEmpty(uriString: String) {
            if (documents[uriString]?.isEmpty() == true) documents.remove(uriString)
        }
    }

    private companion object {
        const val BACKUP_URI = "content://picked/backup.zip"
        const val FIRST_BACKUP_URI = "content://picked/first.zip"
    }
}
