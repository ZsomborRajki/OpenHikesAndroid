package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.common.backup.LibraryArchiveCompletion
import app.openhikes.core.common.backup.LibraryArchiveLayout
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.LibraryBackupOutcome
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryBackupPhotoOriginalsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val phones = mutableListOf<Phone>()
    private val fileIo = InMemoryLibraryArchiveFileIo()

    @After
    fun tearDown() {
        phones.forEach(Phone::close)
    }

    @Test
    fun aSweepBeforeTheRowsCommitKeepsEvenAnOldOriginalAndTheNextSweepReclaimsLeftovers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val hikeId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "First.gpx")
        val photo = source.addPickedPhoto(hikeId, seed = 1)
        source.backup.backUp(BACKUP_URI)
        lateinit var fresh: Phone
        var swept = false
        fresh = newPhone(dispatcher) { disk ->
            object : HikePhotoStore by disk {
                override suspend fun writeOriginal(
                    photoId: String,
                    bytes: ByteArray,
                    pathExtension: String
                ): Result<File> {
                    val result = disk.writeOriginal(photoId, bytes, pathExtension)
                    check(result.getOrThrow().setLastModified(1L))
                    assertThat(fresh.db.hikePhotoDao().getAll()).isEmpty()
                    assertThat(fresh.repository.reclaimOrphanedPhotos().getOrThrow()).isEqualTo(0)
                    swept = true
                    return result
                }
            }
        }

        assertThat(fresh.backup.restore(BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.Restored::class.java)

        assertThat(swept).isTrue()
        val abandoned = File(fresh.photosDir, "abandoned.jpeg").apply {
            writeBytes(byteArrayOf(1))
            check(setLastModified(1L))
        }
        assertThat(fresh.repository.reclaimOrphanedPhotos().getOrThrow()).isEqualTo(1)
        assertThat(abandoned.exists()).isFalse()
        val restored = fresh.db.hikePhotoDao().getAll().single().toDomain()
        assertThat(fresh.photoStore.readOriginalBytes(restored)).isEqualTo(source.photoStore.readOriginalBytes(photo))
    }

    @Test
    fun missingOriginalAtEnumerationAndMarkerOnlyRecordAreCountedDistinctlyAndPreservedAcrossRestore() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val firstHikeId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "First.gpx")
        val secondHikeId = importFixture(source.repository, TestFixtures.thumseeLoopPlacesGpxBytes(), "Second.gpx")
        val missingPhoto = source.addPickedPhoto(firstHikeId, seed = 1)
        val healthyPhoto = source.addPickedPhoto(firstHikeId, seed = 2)
        source.insertMarker(secondHikeId, id = "marker-only", author = "Trail Marker")
        assertThat(source.photoStore.originalFile(missingPhoto)!!.delete()).isTrue()

        val backedUp = source.backup.backUp(BACKUP_URI) as LibraryBackupOutcome.BackedUp
        assertThat(backedUp).isEqualTo(
            LibraryBackupOutcome.BackedUp(hikeCount = 2, photoCount = 1, unavailablePhotoCount = 1)
        )
        assertThat(backedUp.photosLeftOut).isEqualTo(1)

        val entries = zipEntries(fileIo.documents.getValue(BACKUP_URI))
        val photoEntry = entries.entries.single { (name, _) -> name in photoEntryNames(entries) }
        assertThat(photoEntry.key).endsWith("/photos/1.jpeg")
        assertThat(photoEntry.value).isEqualTo(source.photoStore.readOriginalBytes(healthyPhoto))
        val decoded = decodeArchiveHikes(entries)
        val archivedFirst = decoded.getValue(firstHikeId.value).photos.associateBy { it.id }
        assertThat(archivedFirst.getValue(missingPhoto.id).file).isNull()
        assertThat(archivedFirst.getValue(missingPhoto.id).isPlaceOnly).isFalse()
        assertThat(archivedFirst.getValue(healthyPhoto.id).file).isEqualTo("photos/1.jpeg")
        assertThat(decoded.getValue(secondHikeId.value).photos.single().isPlaceOnly).isTrue()

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(
                restoredHikeCount = 2,
                alreadyPresentCount = 0,
                unreadableCount = 0,
                missingPhotoCount = 1
            )
        )
        val restoredFirst = fresh.db.hikePhotoDao().getByHikeId(firstHikeId.value).associateBy { it.id }
        assertThat(restoredFirst.keys).containsExactly(missingPhoto.id, healthyPhoto.id)
        assertThat(fresh.photoStore.hasOriginalFile(restoredFirst.getValue(missingPhoto.id).toDomain())).isFalse()
        assertThat(restoredFirst.getValue(missingPhoto.id).isPlaceOnly).isFalse()
        assertThat(fresh.photoStore.readOriginalBytes(restoredFirst.getValue(healthyPhoto.id).toDomain()))
            .isEqualTo(source.photoStore.readOriginalBytes(healthyPhoto))
        assertThat(fresh.db.hikePhotoDao().getByHikeId(secondHikeId.value).single().isPlaceOnly).isTrue()
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 0, alreadyPresentCount = 2, unreadableCount = 0)
        )
    }

    @Test
    fun originalDisappearingBeforeOpenLeavesNoDanglingReferenceAndCountsOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var lookups = 0
        lateinit var disappearingId: String
        val source = newPhone(dispatcher) { delegate ->
            object : HikePhotoStore by delegate {
                override suspend fun originalFile(photo: HikePhoto): File? {
                    val file = delegate.originalFile(photo)
                    // The preflight sizes it first; it vanishes once the backup itself has listed it.
                    if (photo.id == disappearingId && file != null && ++lookups == 2) file.delete()
                    return file
                }
            }
        }
        val hikeId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Trail.gpx")
        val disappearing = source.repository.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = 1_779_999_900_000L,
            coordinate = NEAR_THUMSEE
        ).getOrThrow()
        disappearingId = disappearing.id
        val healthy = source.addPickedPhoto(hikeId, seed = 2)
        source.insertMarker(hikeId, id = "marker")

        val backedUp = source.backup.backUp(BACKUP_URI)
        assertThat(backedUp).isEqualTo(
            LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 1, unavailablePhotoCount = 1)
        )
        val entries = zipEntries(fileIo.documents.getValue(BACKUP_URI))
        assertThat(photoEntryNames(entries)).containsExactly("hikes/1/photos/2.jpeg")
        val archived = decodeArchiveHikes(entries).getValue(hikeId.value).photos.associateBy { it.id }
        assertThat(archived.getValue(disappearing.id).file).isNull()
        assertThat(archived.getValue(healthy.id).file).isEqualTo("photos/2.jpeg")
        assertThat(archived.getValue("marker").file).isNull()

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(
                restoredHikeCount = 1,
                alreadyPresentCount = 0,
                unreadableCount = 0,
                missingPhotoCount = 1
            )
        )
        val restored = fresh.db.hikePhotoDao().getByHikeId(hikeId.value).associateBy { it.id }
        assertThat(fresh.photoStore.hasOriginalFile(restored.getValue(disappearing.id).toDomain())).isFalse()
        assertThat(fresh.photoStore.readOriginalBytes(restored.getValue(healthy.id).toDomain()))
            .isEqualTo(source.photoStore.readOriginalBytes(healthy))
    }

    @Test
    fun backupCountsMissingDisappearedAndOversizedOriginalsOnceWithoutCountingMarkers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        lateinit var disappearingId: String
        val source = newPhone(dispatcher) { delegate ->
            object : HikePhotoStore by delegate {
                override suspend fun originalFile(photo: HikePhoto): File? {
                    val file = delegate.originalFile(photo)
                    if (photo.id == disappearingId && file != null) file.delete()
                    return file
                }
            }
        }
        val hikeId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Mixed.gpx")
        val healthy = source.addPickedPhoto(hikeId, seed = 1)
        val missingAtEnum = source.addPickedPhoto(hikeId, seed = 2)
        val disappearing = source.addPickedPhoto(hikeId, seed = 3)
        disappearingId = disappearing.id
        val oversized = source.addPickedPhoto(hikeId, seed = 4)
        source.insertMarker(hikeId, id = "marker-mixed")

        val healthySize = source.photoStore.originalFile(healthy)!!.length()
        val oversizedFile = source.photoStore.originalFile(oversized)!!
        oversizedFile.appendBytes(ByteArray(healthySize.toInt() + 1_024))
        source.backup.archiveLimits = LibraryArchiveLimits(maxPhotoBytes = oversizedFile.length() - 1)
        assertThat(source.photoStore.originalFile(missingAtEnum)!!.delete()).isTrue()

        val backedUp = source.backup.backUp(BACKUP_URI) as LibraryBackupOutcome.BackedUp
        assertThat(backedUp).isEqualTo(
            LibraryBackupOutcome.BackedUp(
                hikeCount = 1,
                photoCount = 1,
                oversizedPhotoCount = 1,
                unavailablePhotoCount = 2
            )
        )
        assertThat(backedUp.photosLeftOut).isEqualTo(3)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aJpegSignatureAloneCountsAsInvalidAndRestoresOnlyThePhotoMetadata() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val hikeId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Trail.gpx")
        val photo = source.addPickedPhoto(hikeId, seed = 1)
        val original = checkNotNull(source.photoStore.originalFile(photo))
        val signature = original.readBytes().copyOf(3)
        assertThat(PhotoBitmapDecoder.canOpen(signature)).isFalse()
        original.writeBytes(signature)
        assertThat(source.backup.backUp(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 1)
        )

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(
                restoredHikeCount = 1,
                alreadyPresentCount = 0,
                unreadableCount = 0,
                missingPhotoCount = 0,
                invalidPhotoCount = 1
            )
        )
        val restored = fresh.db.hikePhotoDao().getByHikeId(hikeId.value).single().toDomain()
        assertThat(restored.id).isEqualTo(photo.id)
        assertThat(restored.isPlaceOnly).isFalse()
        assertThat(fresh.photoStore.hasOriginalFile(restored)).isFalse()
    }

    @Test
    fun invalidImageAndDanglingFileOnRestoreKeepMetadataAndPreserveNonOverwritingBehavior() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val hikeId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Restore.gpx")
        val healthy = source.addPickedPhoto(hikeId, seed = 1)
        val invalid = source.addPickedPhoto(hikeId, seed = 2)
        val dangling = source.addPickedPhoto(hikeId, seed = 3)
        source.insertMarker(hikeId, id = "marker-restore")

        assertThat(source.backup.backUp(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 3)
        )
        fileIo.documents[DAMAGED_URI] = tamperArchive(
            sourceZip = fileIo.documents.getValue(BACKUP_URI),
            hikeId = hikeId.value,
            invalidPhotoId = invalid.id,
            danglingPhotoId = dangling.id
        )

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(DAMAGED_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(
                restoredHikeCount = 1,
                alreadyPresentCount = 0,
                unreadableCount = 0,
                missingPhotoCount = 1,
                invalidPhotoCount = 1
            )
        )
        val restored = fresh.db.hikePhotoDao().getByHikeId(hikeId.value).associateBy { it.id }
        assertThat(restored.keys).containsExactly(healthy.id, invalid.id, dangling.id, "marker-restore")
        assertThat(fresh.photoStore.readOriginalBytes(restored.getValue(healthy.id).toDomain()))
            .isEqualTo(source.photoStore.readOriginalBytes(healthy))
        assertThat(fresh.photoStore.hasOriginalFile(restored.getValue(invalid.id).toDomain())).isFalse()
        assertThat(fresh.photoStore.hasOriginalFile(restored.getValue(dangling.id).toDomain())).isFalse()
        assertThat(restored.getValue("marker-restore").isPlaceOnly).isTrue()

        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 0, alreadyPresentCount = 1, unreadableCount = 0)
        )
        assertThat(fresh.photoStore.hasOriginalFile(restored.getValue(invalid.id).toDomain())).isFalse()
    }

    private fun tamperArchive(
        sourceZip: ByteArray,
        hikeId: String,
        invalidPhotoId: String,
        danglingPhotoId: String
    ): ByteArray {
        val entries = zipEntries(sourceZip)
        val pathById = decodeArchiveHikes(entries).getValue(hikeId).photos.associate { it.id to it.file }
        val invalidEntry = "hikes/1/${pathById.getValue(invalidPhotoId)}"
        val danglingEntry = "hikes/1/${pathById.getValue(danglingPhotoId)}"
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                if (name == danglingEntry) continue
                zip.putNextEntry(ZipEntry(name))
                when (name) {
                    invalidEntry -> zip.write("not an image".toByteArray())
                    LibraryArchiveLayout.COMPLETION_FILE_NAME -> {
                        val completion = LibraryArchiveCompletion(hikeCount = 1, photoCount = 2)
                        zip.write(LibraryArchiveCodec.encodeCompletion(completion))
                    }
                    else -> zip.write(bytes)
                }
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private suspend fun Phone.addPickedPhoto(hikeId: HikeId, seed: Int): HikePhoto =
        repository.addPickedPhoto(hikeId, SeededPhotoGenerator.generateJpeg(seed)).getOrThrow()

    private suspend fun Phone.insertMarker(hikeId: HikeId, id: String, author: String? = null) {
        db.hikePhotoDao().insert(
            HikePhotoEntity(
                id = id,
                hikeId = hikeId.value,
                capturedAtEpochMillis = 1_780_000_150_000L,
                latitude = NEAR_THUMSEE.latitude,
                longitude = NEAR_THUMSEE.longitude,
                importedAuthorName = author,
                isPlaceOnly = true
            )
        )
    }

    private suspend fun importFixture(repository: OfflineFirstHikeRepository, bytes: ByteArray, name: String): HikeId =
        (repository.importGpxBytes(bytes, name) as GpxImportResult.Success).importedHikes.single().id

    private fun zipEntries(zipBytes: ByteArray): Map<String, ByteArray> =
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { input ->
            buildMap {
                while (true) {
                    val entry = input.nextEntry ?: break
                    put(entry.name, input.readAllBytes())
                }
            }
        }

    private fun photoEntryNames(entries: Map<String, ByteArray>): List<String> =
        entries.keys.filter { it.contains("/${LibraryArchiveLayout.PHOTOS_DIRECTORY_NAME}/") }

    private fun decodeArchiveHikes(entries: Map<String, ByteArray>): Map<String, ArchivedHike> = entries.entries
        .filter { (name, _) -> name.endsWith("/${LibraryArchiveLayout.HIKE_RECORD_FILE_NAME}") }
        .mapNotNull { (_, bytes) -> LibraryArchiveCodec.decodeHike(ByteArrayInputStream(bytes)) }
        .associateBy { it.id }

    private fun TestScope.newPhone(
        dispatcher: CoroutineDispatcher,
        photoStoreDecorator: (HikePhotoStore) -> HikePhotoStore = { it }
    ): Phone = Phone(context, dispatcher, fileIo, backgroundScope, photoStoreDecorator).also(phones::add)

    private class Phone(
        context: Context,
        dispatcher: CoroutineDispatcher,
        fileIo: LibraryArchiveFileIo,
        applicationScope: CoroutineScope,
        photoStoreDecorator: (HikePhotoStore) -> HikePhotoStore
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
            photoStore = photoStoreDecorator(store)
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
            defaultDispatcher = dispatcher
        )

        fun close() {
            db.close()
            localDb.close()
            photosDir.deleteRecursively()
        }
    }

    private companion object {
        const val BACKUP_URI = "content://picked/backup.zip"
        const val DAMAGED_URI = "content://picked/damaged.zip"
        val NEAR_THUMSEE = GeoCoordinate(47.7185, 12.8318)
    }
}
