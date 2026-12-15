package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeArchiveImportStoreTest {
    private val devices = mutableListOf<TestDevice>()

    @After
    fun tearDown() {
        devices.forEach(TestDevice::close)
    }

    @Test
    fun appProducedArchiveRestoresRoutePlacesAndPhotosOnAFreshInstall() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        val anchored = source.repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = FIXTURE_START_MILLIS + 5_000L,
            coordinate = GeoCoordinate(47.718598, 12.831420)
        ).getOrThrow()
        val unanchored = source.repo.addPickedPhoto(
            hikeId = hikeId,
            bytes = SeededPhotoGenerator.generateJpeg(2),
            assetLocalIdentifier = null,
            fallbackCoordinate = null,
            placeId = null
        ).getOrThrow()
        assertThat(unanchored.coordinate).isNull()
        val original = source.repo.observeHike(hikeId).first()!!

        val restoredDevice = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to source.exportArchive(hikeId)))
        val result = restoredDevice.repo.importGpxUri(ARCHIVE_URI)

        val restored = restoredDevice.singleRestoredHike(result)
        assertThat(restored.displayTitle).isEqualTo(original.displayTitle)
        assertThat(restored.dateEpochMillis).isEqualTo(original.dateEpochMillis)
        assertThat(restored.route.map { it.coordinate }).isEqualTo(original.route.map { it.coordinate })
        assertThat(restored.places.map { it.name }).containsExactly("Boathouse", "Thumsee Spring").inOrder()
        assertThat(restored.photos).hasSize(2)
        assertThat(restored.photos.none { it.isPlaceOnly }).isTrue()

        val restoredAnchored = restored.photos.single { it.coordinate != null }
        assertThat(restoredAnchored.coordinate).isEqualTo(anchored.coordinate)
        assertThat(restoredAnchored.capturedAtEpochMillis).isEqualTo(anchored.capturedAtEpochMillis)
        assertThat(restoredDevice.repo.readPhotoBytes(restoredAnchored))
            .isEqualTo(source.repo.readPhotoBytes(anchored))

        val restoredUnanchored = restored.photos.single { it.coordinate == null }
        assertThat(restoredDevice.repo.readPhotoBytes(restoredUnanchored))
            .isEqualTo(source.repo.readPhotoBytes(unanchored))
        assertThat(restoredUnanchored.capturedAtEpochMillis).isEqualTo(restored.dateEpochMillis)
        assertThat(restoredDevice.repo.readPhotoThumbnailBytes(restoredUnanchored)).isNotEmpty()
    }

    @Test
    fun commonsCopyKeepsItsAuthorAndLicenseThroughTheArchive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        val commons = HikePhoto(
            id = "commons-1",
            hikeId = hikeId,
            capturedAtEpochMillis = FIXTURE_START_MILLIS + 9_000L,
            coordinate = GeoCoordinate(47.719474, 12.830948),
            importedFromListingId = "listing-thumsee",
            importedAuthorName = "Bavarian Hiker",
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee.jpg"
            )
        )
        source.photoStore.writeOriginal(commons.id, SeededPhotoGenerator.generateJpeg(3), "jpeg").getOrThrow()
        source.portableDb.hikePhotoDao().insert(commons.toEntity())

        val restoredDevice = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to source.exportArchive(hikeId)))
        val restored = restoredDevice.singleRestoredHike(restoredDevice.repo.importGpxUri(ARCHIVE_URI))

        val photo = restored.photos.single()
        assertThat(photo.isPlaceOnly).isFalse()
        assertThat(photo.importedAuthorName).isEqualTo("Bavarian Hiker")
        assertThat(photo.license?.name).isEqualTo("CC BY-SA 4.0")
        assertThat(photo.license?.sourceUrl).isEqualTo("https://commons.wikimedia.org/wiki/File:Thumsee.jpg")
        assertThat(restoredDevice.repo.readPhotoBytes(photo)).isEqualTo(source.repo.readPhotoBytes(commons))
    }

    @Test
    fun restoreCancelledAfterItsRowsCommitKeepsThePhotoFilesTheyReference() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        source.repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(5),
            capturedAtEpochMillis = FIXTURE_START_MILLIS + 5_000L,
            coordinate = GeoCoordinate(47.718598, 12.831420)
        ).getOrThrow()
        val localStateWrite = LocalStateWriteGate()
        val restoredDevice = newDevice(
            dispatcher,
            documents = mapOf(ARCHIVE_URI to source.exportArchive(hikeId)),
            localStateWrite = localStateWrite
        )

        // The hiker leaves while the restore writes local state, after the hike and photo rows commit.
        val restore = launch { restoredDevice.repo.importGpxUri(ARCHIVE_URI) }
        localStateWrite.reached.await()
        restore.cancel()
        localStateWrite.release.complete(Unit)
        restore.join()

        val restoredId = restoredDevice.portableDb.hikeDao().getAllFinishedHikes().single().id
        val restored = requireNotNull(restoredDevice.repo.observeHike(HikeId(restoredId)).first())
        val photo = restored.photos.single()
        assertThat(photo.isPlaceOnly).isFalse()
        assertThat(restoredDevice.repo.hasPhotoFile(photo)).isTrue()
    }

    @Test
    fun archiveListingMorePlacesThanTheArchiveBoundIsRefusedRatherThanCut() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        val archive = source.exportArchive(hikeId)
        val crowded = rewriteGpx(archive.bytes) { gpx ->
            val extraPlaces = (0..HikeArchiveLimits.STANDARD_MAX_PLACES).joinToString("") { index ->
                "<wpt lat=\"47.7186\" lon=\"12.8314\"><name>Place $index</name></wpt>"
            }
            gpx.replaceFirst("<trk>", "$extraPlaces<trk>")
        }

        val restoredDevice = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to archive.copy(bytes = crowded)))
        val result = restoredDevice.repo.importGpxUri(ARCHIVE_URI)

        assertThat(result).isEqualTo(GpxImportResult.Failure(GpxImportFailure.TOO_LARGE))
        assertThat(restoredDevice.portableDb.hikeDao().getAllFinishedHikes()).isEmpty()
        assertThat(restoredDevice.photosDir.walkTopDown().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun photoMissingFromTheArchiveStaysAPlaceOnlyMarker() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        source.repo.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(4),
            capturedAtEpochMillis = FIXTURE_START_MILLIS + 5_000L,
            coordinate = GeoCoordinate(47.718598, 12.831420)
        ).getOrThrow()
        val archive = source.exportArchive(hikeId)
        val withoutPhotos = rewriteZip(archive.bytes) { name -> !name.contains("/Photos/") }

        val restoredDevice = newDevice(
            dispatcher,
            documents = mapOf(ARCHIVE_URI to archive.copy(bytes = withoutPhotos))
        )
        val restored = restoredDevice.singleRestoredHike(restoredDevice.repo.importGpxUri(ARCHIVE_URI))

        val marker = restored.photos.single()
        assertThat(marker.isPlaceOnly).isTrue()
        assertThat(marker.coordinate).isEqualTo(GeoCoordinate(47.718598, 12.831420))
        assertThat(restoredDevice.repo.hasPhotoFile(marker)).isFalse()
    }

    @Test
    fun zipWithoutAGpxIsRefusedAndLeavesNothingBehind() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val notAnArchive = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("Holiday/Photos/photo-1.jpeg"))
                zip.write(SeededPhotoGenerator.generateJpeg(5))
                zip.closeEntry()
            }
        }.toByteArray()
        val device = newDevice(
            dispatcher,
            documents = mapOf(ARCHIVE_URI to GpxFilePayload(fileName = "Holiday.zip", bytes = notAnArchive))
        )

        val result = device.repo.importGpxUri(ARCHIVE_URI)

        assertThat(result).isEqualTo(GpxImportResult.Failure(GpxImportFailure.UNREADABLE))
        assertThat(device.repo.hikes.first()).isEmpty()
        assertThat(device.photosDir.walkTopDown().filter { it.isFile }.toList()).isEmpty()
        assertThat(device.stagingLeftovers()).isEmpty()
    }

    private fun newDevice(
        dispatcher: CoroutineDispatcher,
        documents: Map<String, GpxFilePayload> = emptyMap(),
        localStateWrite: LocalStateWriteGate? = null
    ): TestDevice = TestDevice(dispatcher, documents, localStateWrite).also(devices::add)

    /** Holds the first local-state write until [release], announcing it through [reached]. */
    private class LocalStateWriteGate {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        fun wrap(dao: HikeLocalStateDao): HikeLocalStateDao = object : HikeLocalStateDao by dao {
            override suspend fun upsert(entity: HikeLocalStateEntity) {
                if (!reached.isCompleted) {
                    reached.complete(Unit)
                    release.await()
                }
                dao.upsert(entity)
            }
        }
    }

    private fun rewriteGpx(bytes: ByteArray, transform: (String) -> String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            ZipOutputStream(out).use { output ->
                var entry = input.nextEntry
                while (entry != null) {
                    output.putNextEntry(ZipEntry(entry.name))
                    if (entry.name.endsWith(".gpx")) {
                        output.write(transform(input.readBytes().decodeToString()).encodeToByteArray())
                    } else {
                        input.copyTo(output)
                    }
                    output.closeEntry()
                    entry = input.nextEntry
                }
            }
        }
        return out.toByteArray()
    }

    private fun rewriteZip(bytes: ByteArray, keep: (String) -> Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            ZipOutputStream(out).use { output ->
                var entry = input.nextEntry
                while (entry != null) {
                    if (keep(entry.name)) {
                        output.putNextEntry(ZipEntry(entry.name))
                        input.copyTo(output)
                        output.closeEntry()
                    }
                    entry = input.nextEntry
                }
            }
        }
        return out.toByteArray()
    }

    /** One install of the app: its own databases, photo folder, and documents the picker can hand over. */
    private class TestDevice(
        dispatcher: CoroutineDispatcher,
        documents: Map<String, GpxFilePayload>,
        localStateWrite: LocalStateWriteGate?
    ) {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        val portableDb: OpenHikesDatabase = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        private val localDb: OpenHikesLocalDatabase =
            Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        private val fileIo = TestPhotoFileIo()
        val photosDir: File
        val photoStore: HikePhotoStore
        val repo: OfflineFirstHikeRepository

        init {
            val (dir, store) = createTestPhotoStore(dispatcher, context)
            photosDir = dir
            photoStore = store
            repo = OfflineFirstHikeRepository(
                context = context,
                database = portableDb,
                hikeDao = portableDb.hikeDao(),
                trailPointDao = portableDb.trailPointDao(),
                hikePhotoDao = portableDb.hikePhotoDao(),
                hikeWalkDao = portableDb.hikeWalkDao(),
                hikeLocalStateDao = localDb.hikeLocalStateDao().let { dao -> localStateWrite?.wrap(dao) ?: dao },
                photoStore = store,
                photoLibraryMirror = TestPhotoLibraryMirror(),
                photoFileIo = fileIo,
                commonsPhotoSource = FakeCommonsPhotoSource(),
                communityStagingManager = createTestStagingManager(dispatcher),
                gpxFileSource = object : GpxFileSource {
                    override suspend fun read(uriString: String): GpxFilePayload? = documents[uriString]
                },
                gpxFileSink = object : GpxFileSink {
                    override suspend fun write(uriString: String, xml: String): Result<Unit> = Result.success(Unit)
                },
                bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                    override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
                },
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                clock = TestClock(RESTORE_NOW_MILLIS),
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
        }

        suspend fun importPlacesFixture(): HikeId {
            val result = repo.importGpxBytes(
                bytes = TestFixtures.thumseeLoopPlacesGpxBytes(),
                fileName = "${TestFixtures.THUMSEE_LOOP_PLACES_NAME}.gpx"
            ) as GpxImportResult.Success
            return result.importedHikes.single().id
        }

        suspend fun exportArchive(hikeId: HikeId): GpxFilePayload {
            repo.exportHikeArchiveToUri(hikeId, EXPORT_URI).getOrThrow()
            return GpxFilePayload(
                fileName = "Thumsee Loop.zip",
                bytes = fileIo.writtenArchiveByUri.getValue(EXPORT_URI)
            )
        }

        suspend fun singleRestoredHike(result: GpxImportResult): Hike {
            assertThat(result).isInstanceOf(GpxImportResult.Success::class.java)
            val summary = (result as GpxImportResult.Success).importedHikes.single()
            return requireNotNull(repo.observeHike(summary.id).first())
        }

        fun stagingLeftovers(): List<File> = File(context.cacheDir, HikeArchiveImportStore.STAGING_DIR_NAME)
            .walkTopDown()
            .filter { it.isFile }
            .toList()

        fun close() {
            portableDb.close()
            localDb.close()
            photosDir.deleteRecursively()
        }
    }

    private companion object {
        const val ARCHIVE_URI = "content://downloads/thumsee-loop.zip"
        const val EXPORT_URI = "content://exports/thumsee-loop.zip"
        const val FIXTURE_START_MILLIS = 1_767_225_600_000L
        const val RESTORE_NOW_MILLIS = 1_780_000_000_000L
    }
}
