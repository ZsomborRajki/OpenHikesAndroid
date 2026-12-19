package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeOriginalRouteChunkEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRawRouteChunkEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.database.entity.PendingCommonsPhotoEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailPlaceFact
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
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
class LibraryBackupRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val phones = mutableListOf<Phone>()
    private val fileIo = InMemoryLibraryArchiveFileIo()

    @After
    fun tearDown() {
        phones.forEach(Phone::close)
    }

    @Test
    fun seededLibraryRoundTripsOntoAnEmptyInstallWithoutDeviceBoundState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val seeded = seedLibrary(source)
        assertThat(source.db.hikeDao().getRecordingHikeIds()).containsExactly("recording-draft")
        assertThat(source.localDb.hikeLocalStateDao().getAll().mapNotNull { it.listOrder }).isNotEmpty()

        val backedUp = source.backup.backUp(BACKUP_URI)

        assertThat(backedUp).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 2))
        val fresh = newPhone(dispatcher)
        val restored = fresh.backup.restore(BACKUP_URI)

        assertThat(restored).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 3, alreadyPresentCount = 0, unreadableCount = 0)
        )
        assertThat(fresh.db.hikeDao().getAllFinishedHikes()).isEqualTo(source.db.hikeDao().getAllFinishedHikes())
        assertThat(fresh.db.hikeDao().getRecordingHikeIds()).isEmpty()
        for (hike in source.db.hikeDao().getAllFinishedHikes()) {
            assertSamePortableRows(source, fresh, hike.id)
        }
        val restoredPhotos = fresh.db.hikePhotoDao().getByHikeId(seeded.styledHikeId)
        assertThat(restoredPhotos.map { it.assetLocalIdentifier }).containsExactly(null, null)
        for (photo in restoredPhotos) {
            assertThat(fresh.photoStore.readOriginalBytes(photo.toDomain()))
                .isEqualTo(source.photoStore.readOriginalBytes(photo.toDomain()))
        }
        val localStates = fresh.localDb.hikeLocalStateDao().getAll()
        assertThat(localStates.map { it.hikeId }).containsExactlyElementsIn(seeded.finishedHikeIds)
        assertThat(localStates.map { it.listOrder }.distinct()).containsExactly(null)
        assertThat(localStates.map { it.ownsRecordingDraft }.distinct()).containsExactly(false)
        assertThat(localStates.map { it.walkInProgressJson }.distinct()).containsExactly(null)
        assertThat(context.cacheDir.resolve("library_restore").listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun restoringOverALibraryThatHoldsSomeHikesAddsOnlyTheMissingOnesAndNeverDuplicates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val sharedHikeId = importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Shared.gpx")
        assertThat(source.backup.backUp(FIRST_BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.BackedUp::class.java)
        val newHikeId = importFixture(source.repository, TestFixtures.thumseeLoopPlacesGpxBytes(), "New.gpx")
        val osm = TrailPlaceOsm("node", 7L, listOf(TrailPlaceFact(TrailPlaceFact.Kind.ELEVATION, "1200")))
        source.addPlace(newHikeId, id = "", name = "Hut", osm = osm)
        source.addPlace(newHikeId, id = COLLIDING_PLACE_ID, name = "Lake")
        source.repository.addPickedPhoto(newHikeId, SeededPhotoGenerator.generateJpeg(7), placeId = COLLIDING_PLACE_ID)
            .getOrThrow()
        val osmPlaceId = source.db.trailPointDao().getByHikeId(newHikeId.value).single { it.name == "Hut" }.id
        assertThat(source.backup.backUp(BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.BackedUp::class.java)

        val phone = newPhone(dispatcher)
        phone.backup.restore(FIRST_BACKUP_URI)
        phone.repository.renameHike(sharedHikeId, "Renamed on this phone").getOrThrow()
        phone.addPlace(sharedHikeId, id = "added-here", name = "Bench")
        val ownHikeId = importFixture(phone.repository, TestFixtures.thumseeWalkThenDriveGpxBytes(), "Own.gpx")
        phone.addPlace(ownHikeId, id = COLLIDING_PLACE_ID, name = "Mine")
        val sharedBefore = phone.db.hikeDao().getHikeById(sharedHikeId.value)
        assertThat(sharedBefore?.customName).isEqualTo("Renamed on this phone")
        val sharedPlacesBefore = phone.db.trailPointDao().getByHikeId(sharedHikeId.value)

        val merged = phone.backup.restore(BACKUP_URI)

        assertThat(merged).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 1, unreadableCount = 0)
        )
        assertThat(phone.db.hikeDao().getAllFinishedHikes().map { it.id })
            .containsExactly(sharedHikeId.value, newHikeId.value, ownHikeId.value)
        assertThat(phone.db.hikeDao().getHikeById(sharedHikeId.value)).isEqualTo(sharedBefore)
        assertThat(phone.db.trailPointDao().getByHikeId(sharedHikeId.value)).isEqualTo(sharedPlacesBefore)
        assertThat(phone.db.trailPointDao().getById(COLLIDING_PLACE_ID)?.hikeId).isEqualTo(ownHikeId.value)
        val restoredPlaces = phone.db.trailPointDao().getByHikeId(newHikeId.value)
        assertThat(restoredPlaces.single { it.name == "Hut" }.id).isEqualTo(osmPlaceId)
        assertThat(restoredPlaces.single { it.name == "Hut" }.toDomain().osm).isEqualTo(osm)
        val restoredPlace = restoredPlaces.single { it.name == "Lake" }
        assertThat(restoredPlace.id).isNotEqualTo(COLLIDING_PLACE_ID)
        val restoredPhoto = phone.db.hikePhotoDao().getByHikeId(newHikeId.value).single()
        assertThat(restoredPhoto.placeId).isEqualTo(restoredPlace.id)
        assertThat(phone.photoStore.hasOriginalFile(restoredPhoto.toDomain())).isTrue()

        val again = phone.backup.restore(BACKUP_URI)

        assertThat(again).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 0, alreadyPresentCount = 2, unreadableCount = 0)
        )
        assertThat(phone.db.hikeDao().getAllFinishedHikes()).hasSize(3)
        assertThat(phone.db.hikePhotoDao().getAll()).hasSize(1)
        assertThat(phone.photosDir.listFiles()!!.filter { it.isFile }).hasSize(1)
    }

    @Test
    fun restoreSkipsUnreadableHikeRecordsAndRefusesFilesThatAreNotBackups() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Only.gpx")
        source.backup.backUp(BACKUP_URI)
        val damaged = ByteArrayOutputStream()
        ZipOutputStream(damaged).use { zip ->
            zip.copyEntriesFrom(fileIo.documents.getValue(BACKUP_URI))
            zip.putNextEntry(ZipEntry("hikes/99/hike.json"))
            zip.write("""{"id":"../../escape","title":"x","distanceMeters":1,"dateEpochMillis":0}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("hikes/100/hike.json"))
            zip.write("not json".toByteArray())
            zip.closeEntry()
        }
        fileIo.documents[DAMAGED_URI] = damaged.toByteArray()
        fileIo.documents[GPX_URI] = TestFixtures.thumseeLoopFastGpxBytes()
        val newer = ByteArrayOutputStream()
        ZipOutputStream(newer).use { zip ->
            zip.putNextEntry(ZipEntry("library.json"))
            zip.write(
                LibraryArchiveCodec.encodeManifest(
                    LibraryArchiveManifest(version = 2, createdAtEpochMillis = 0L, hikeCount = 0)
                )
            )
            zip.closeEntry()
        }
        fileIo.documents[NEWER_URI] = newer.toByteArray()
        val phone = newPhone(dispatcher)

        assertThat(phone.backup.restore(DAMAGED_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 0, unreadableCount = 2)
        )
        assertThat(phone.backup.restore(GPX_URI)).isEqualTo(restoreFailure(LibraryBackupFailure.NOT_A_BACKUP))
        assertThat(phone.backup.restore(NEWER_URI)).isEqualTo(restoreFailure(LibraryBackupFailure.NEWER_VERSION))
        assertThat(phone.backup.restore("content://missing")).isEqualTo(restoreFailure(LibraryBackupFailure.UNREADABLE))
        assertThat(phone.db.hikeDao().getAllFinishedHikes()).hasSize(1)
    }

    @Test
    fun anOriginalLargerThanARestoreAcceptsKeepsItsRecordButStaysOutSoTheBackupStillRestores() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val seeded = seedLibrary(source)
        val photoIds = source.db.hikePhotoDao().getByHikeId(seeded.styledHikeId).map { it.id }
        val largest = source.db.hikePhotoDao().getByHikeId(seeded.styledHikeId)
            .maxOf { source.photoStore.originalFile(it.toDomain())!!.length() }
        source.backup.archiveLimits = LibraryArchiveLimits(maxPhotoBytes = largest - 1)

        val backedUp = source.backup.backUp(BACKUP_URI)

        assertThat(backedUp).isEqualTo(
            LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 0, oversizedPhotoCount = 2)
        )
        assertThat((backedUp as LibraryBackupOutcome.BackedUp).photosLeftOut).isEqualTo(2)
        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(
                restoredHikeCount = 3,
                alreadyPresentCount = 0,
                unreadableCount = 0,
                missingPhotoCount = 2,
                invalidPhotoCount = 0
            )
        )
        val restored = fresh.db.hikePhotoDao().getByHikeId(seeded.styledHikeId)
        assertThat(restored.map { it.id }).containsExactlyElementsIn(photoIds)
        assertThat(restored.mapNotNull { fresh.photoStore.originalFile(it.toDomain()) }).isEmpty()
    }

    @Test
    fun backupThatFailsPartWayIsDeletedInsteadOfLeftTruncated() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        seedLibrary(source)
        fileIo.failWritesAfterBytes = 2_000

        val outcome = source.backup.backUp(BACKUP_URI)

        assertThat(outcome).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.WRITE_FAILED)
        )
        assertThat(fileIo.deleted).containsExactly(BACKUP_URI)
        assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
    }

    @Test
    fun runsOneOperationAtATimeAndKeepsItsOutcomeUntilDismissed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher, applicationScope = this)
        importFixture(source.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Only.gpx")

        val today = LocalDate.ofInstant(Instant.ofEpochMilli(1_780_000_000_000L), ZoneId.systemDefault())
        assertThat(source.backup.backupFileName()).isEqualTo("OpenHikes Library $today.zip")
        assertThat(source.backup.startBackup(BACKUP_URI)).isTrue()
        assertThat(source.backup.state.value).isEqualTo(LibraryBackupState.Running(LibraryBackupOperation.BACK_UP))
        assertThat(source.backup.startRestore(BACKUP_URI)).isFalse()

        assertThat(source.backup.state.first { it is LibraryBackupState.Finished }).isEqualTo(
            LibraryBackupState.Finished(LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 0))
        )
        source.backup.dismissOutcome()
        assertThat(source.backup.state.value).isEqualTo(LibraryBackupState.Idle)
        assertThat(source.backup.startRestore(BACKUP_URI)).isTrue()
        assertThat(source.backup.state.first { it is LibraryBackupState.Finished }).isEqualTo(
            LibraryBackupState.Finished(
                LibraryBackupOutcome.Restored(restoredHikeCount = 0, alreadyPresentCount = 1, unreadableCount = 0)
            )
        )
    }

    /**
     * A launch whose library could not be opened runs on an empty stand-in. A backup of it must not
     * replace a real one the hiker picked, and a restore must not write photos named by the
     * archive's IDs, which are the kept library's own photo files.
     */
    @Test
    fun aLaunchOnTemporaryStorageNeitherBacksUpNorRestoresAndLeavesEveryFileAlone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        seedLibrary(source)
        assertThat(source.backup.backUp(BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.BackedUp::class.java)
        val realBackup = fileIo.documents.getValue(BACKUP_URI).copyOf()
        fileIo.documents[FIRST_BACKUP_URI] = ByteArray(0)
        val temporary = newPhone(
            dispatcher,
            applicationScope = this,
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )

        assertThat(temporary.backup.startBackup(BACKUP_URI)).isTrue()
        assertThat(temporary.backup.state.first { it is LibraryBackupState.Finished }).isEqualTo(
            LibraryBackupState.Finished(
                LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.LIBRARY_UNAVAILABLE)
            )
        )
        temporary.backup.dismissOutcome()
        assertThat(temporary.backup.startBackup(FIRST_BACKUP_URI)).isTrue()
        temporary.backup.state.first { it is LibraryBackupState.Finished }
        temporary.backup.dismissOutcome()
        assertThat(temporary.backup.startRestore(BACKUP_URI)).isTrue()
        assertThat(temporary.backup.state.first { it is LibraryBackupState.Finished }).isEqualTo(
            LibraryBackupState.Finished(
                LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, LibraryBackupFailure.LIBRARY_UNAVAILABLE)
            )
        )

        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(realBackup)
        // The save dialog's new, empty file is the only document a refused backup removes.
        assertThat(fileIo.deleted).containsExactly(FIRST_BACKUP_URI)
        assertThat(fileIo.opened).containsExactly(BACKUP_URI)
        assertThat(temporary.db.hikeDao().getAllFinishedHikes()).isEmpty()
        assertThat(temporary.photosDir.walkTopDown().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun largeEditedHikeAlongsideSmallHikeRoundTripsAtExactRecordTotalAndItemLimits() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val seeded = seedEditedAndSmallLibrary(source)

        assertThat(source.backup.backUp(FIRST_BACKUP_URI))
            .isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 2, photoCount = 2))
        val entrySizes = zipEntrySizes(fileIo.documents.getValue(FIRST_BACKUP_URI))
        val largeRecordBytes = entrySizes.filterKeys { it.endsWith("/hike.json") }.values.max()
        val totalBytes = entrySizes.values.sum()
        val exactLimits = LibraryArchiveLimits(
            maxEntries = 6,
            maxHikes = 2,
            maxPhotos = 2,
            maxHikeRecordBytes = largeRecordBytes,
            maxTotalBytes = totalBytes,
            maxRoutePoints = 420,
            maxPlacesPerHike = 3,
            maxWalksPerHike = 2,
            maxPhotosPerHike = 2
        )
        source.backup.archiveLimits = exactLimits

        val backedUp = source.backup.backUp(BACKUP_URI)

        assertThat(backedUp).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 2, photoCount = 2))
        val fresh = newPhone(dispatcher).apply { backup.archiveLimits = exactLimits }
        val restored = fresh.backup.restore(BACKUP_URI)

        assertThat(restored).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 2, alreadyPresentCount = 0, unreadableCount = 0)
        )
        assertThat(fresh.db.hikeDao().getAllFinishedHikes()).isEqualTo(source.db.hikeDao().getAllFinishedHikes())
        assertSamePortableRows(source, fresh, seeded.largeHikeId)
        assertSamePortableRows(source, fresh, seeded.smallHikeId)
        for (hikeId in listOf(seeded.largeHikeId, seeded.smallHikeId)) {
            for (photo in fresh.db.hikePhotoDao().getByHikeId(hikeId)) {
                assertThat(fresh.photoStore.readOriginalBytes(photo.toDomain()))
                    .isEqualTo(source.photoStore.readOriginalBytes(photo.toDomain()))
            }
        }
    }

    @Test
    fun backupJustBeyondRecordTotalOrItemLimitsIsRefusedBeforeWritingAndKeepsLibraryAndOldBackup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val seeded = seedEditedAndSmallLibrary(source)
        assertThat(source.backup.backUp(FIRST_BACKUP_URI))
            .isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 2, photoCount = 2))
        val entrySizes = zipEntrySizes(fileIo.documents.getValue(FIRST_BACKUP_URI))
        val largeRecordBytes = entrySizes.filterKeys { it.endsWith("/hike.json") }.values.max()
        val totalBytes = entrySizes.values.sum()
        val baseline = LibraryArchiveLimits(
            maxEntries = 6,
            maxHikes = 2,
            maxPhotos = 2,
            maxHikeRecordBytes = largeRecordBytes,
            maxTotalBytes = totalBytes,
            maxRoutePoints = 420,
            maxPlacesPerHike = 3,
            maxWalksPerHike = 2,
            maxPhotosPerHike = 2
        )
        val expectedHikes = source.db.hikeDao().getAllFinishedHikes()
        val expectedPhotos = source.db.hikePhotoDao().getAll()

        val overLimitConfigs = listOf(
            baseline.copy(maxHikeRecordBytes = largeRecordBytes - 1),
            baseline.copy(maxTotalBytes = totalBytes - 1),
            baseline.copy(maxEntries = 5),
            baseline.copy(maxHikes = 1),
            baseline.copy(maxPhotos = 1),
            baseline.copy(maxRoutePoints = 419),
            baseline.copy(maxPlacesPerHike = 2),
            baseline.copy(maxWalksPerHike = 1),
            baseline.copy(maxPhotosPerHike = 1)
        )

        val previousBackup = fileIo.documents.getValue(FIRST_BACKUP_URI)

        for (tooTight in overLimitConfigs) {
            fileIo.deleted.clear()
            fileIo.opened.clear()
            source.backup.archiveLimits = tooTight
            // The save picker's new, still-empty document, and an older backup the hiker chose to replace.
            fileIo.documents[BACKUP_URI] = ByteArray(0)
            val tooLarge = LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.TOO_LARGE)

            assertThat(source.backup.backUp(BACKUP_URI)).isEqualTo(tooLarge)
            assertThat(source.backup.backUp(FIRST_BACKUP_URI)).isEqualTo(tooLarge)

            assertThat(fileIo.opened).isEmpty()
            assertThat(fileIo.deleted).containsExactly(BACKUP_URI)
            assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
            assertThat(fileIo.documents.getValue(FIRST_BACKUP_URI)).isEqualTo(previousBackup)
            assertThat(source.db.hikeDao().getAllFinishedHikes()).isEqualTo(expectedHikes)
            assertThat(source.db.hikePhotoDao().getAll()).isEqualTo(expectedPhotos)
            assertThat(source.db.trailPointDao().getByHikeId(seeded.largeHikeId)).hasSize(3)
            assertThat(source.db.trailPointDao().getByHikeId(seeded.smallHikeId)).hasSize(1)
        }
    }

    @Test
    fun backupRefusesTruncatedRouteBlobMissingChunksAndUnexpectedPointCountBeforeOpeningDestination() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fivePoints = fivePointRouteWithPause()
        val fivePointDistance = RouteGeometry.routeLengthMeters(fivePoints)
        val encoded = RouteBlobCodec.encode(fivePoints)
        val multiChunks = RouteBlobCodec.encodeChunked(fivePoints, maxChunkBytes = 32)
        assertThat(multiChunks.size).isAtLeast(3)

        val corruptionCases = listOf(
            // Truncated blob (last byte missing).
            { expectedCount: Int -> expectedCount to listOf(0 to encoded.copyOf(encoded.size - 1)) },
            // Missing all chunks while routePointCount > 0.
            { expectedCount: Int -> expectedCount to emptyList<Pair<Int, ByteArray>>() },
            // Missing middle chunk.
            { expectedCount: Int ->
                expectedCount to multiChunks.mapIndexedNotNull { idx, bytes ->
                    if (idx == 1) null else idx to bytes
                }
            },
            // Missing last chunk.
            { expectedCount: Int ->
                expectedCount to multiChunks.dropLast(1).mapIndexed { idx, bytes -> idx to bytes }
            },
            // Unexpected point count (valid 4-point blob for a hike claiming 5 points).
            { expectedCount: Int ->
                expectedCount to listOf(0 to RouteBlobCodec.encode(fivePoints.dropLast(1)))
            }
        )

        for (buildCorrupt in corruptionCases) {
            val source = newPhone(dispatcher)
            val (expectedCount, chunks) = buildCorrupt(fivePoints.size)
            val hike = finishedHikeEntity(
                id = "corrupt-route-hike",
                distanceMeters = fivePointDistance,
                routePointCount = expectedCount
            )
            source.db.hikeDao().insertHikeWithRoute(
                hike,
                chunks.map { (idx, blob) -> HikeRouteChunkEntity(hike.id, idx, blob) }
            )
            val existingBackup = byteArrayOf(1, 2, 3, 4)
            fileIo.deleted.clear()
            fileIo.opened.clear()
            fileIo.documents[BACKUP_URI] = ByteArray(0)
            fileIo.documents[FIRST_BACKUP_URI] = existingBackup.copyOf()

            val expectedFailure = LibraryBackupOutcome.Failed(
                LibraryBackupOperation.BACK_UP,
                LibraryBackupFailure.UNREADABLE_ROUTE
            )
            assertThat(source.backup.backUp(BACKUP_URI)).isEqualTo(expectedFailure)
            assertThat(source.backup.backUp(FIRST_BACKUP_URI)).isEqualTo(expectedFailure)
            assertThat(fileIo.opened).isEmpty()
            assertThat(fileIo.deleted).containsExactly(BACKUP_URI)
            assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
            assertThat(fileIo.documents.getValue(FIRST_BACKUP_URI)).isEqualTo(existingBackup)
            assertThat(source.db.hikeDao().getHikeById(hike.id)).isEqualTo(hike)
        }
    }

    @Test
    fun backupRefusesDamagedPreEditOrRawRouteWithoutWriting() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fivePoints = fivePointRouteWithPause()
        val intactBlob = RouteBlobCodec.encode(fivePoints)
        val truncatedBlob = intactBlob.copyOf(intactBlob.size - 1)
        val edit = RouteEdit(
            original = RouteEdit.Original(distanceMeters = 33.36, dateEpochMillis = 1_780_000_000_000L)
        )

        // Damaged pre-edit (original) route blob.
        val damagedOriginal = newPhone(dispatcher)
        val originalHike = finishedHikeEntity(
            id = "damaged-original",
            distanceMeters = 33.36,
            routePointCount = fivePoints.size,
            routeEditJson = encodeRouteEdit(edit)
        )
        damagedOriginal.db.hikeDao().insertHikeWithRoute(
            originalHike,
            listOf(HikeRouteChunkEntity(originalHike.id, 0, intactBlob))
        )
        damagedOriginal.db.hikeDao().insertOriginalRouteChunks(
            listOf(HikeOriginalRouteChunkEntity(originalHike.id, 0, truncatedBlob))
        )
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        assertThat(damagedOriginal.backup.backUp(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.UNREADABLE_ROUTE)
        )
        assertThat(fileIo.opened).isEmpty()

        // Missing original route chunks when RouteEdit.Original expects undo history.
        val missingOriginal = newPhone(dispatcher)
        missingOriginal.db.hikeDao().insertHikeWithRoute(
            originalHike.copy(id = "missing-original"),
            listOf(HikeRouteChunkEntity("missing-original", 0, intactBlob))
        )
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        assertThat(missingOriginal.backup.backUp(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.UNREADABLE_ROUTE)
        )
        assertThat(fileIo.opened).isEmpty()

        // Damaged raw route blob.
        val damagedRaw = newPhone(dispatcher)
        val rawHike = finishedHikeEntity(
            id = "damaged-raw",
            distanceMeters = 33.36,
            routePointCount = fivePoints.size
        )
        damagedRaw.db.hikeDao().insertHikeWithRoute(
            rawHike,
            listOf(HikeRouteChunkEntity(rawHike.id, 0, intactBlob))
        )
        damagedRaw.db.hikeDao().insertRawRouteChunks(
            listOf(HikeRawRouteChunkEntity(rawHike.id, 0, truncatedBlob))
        )
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        assertThat(damagedRaw.backup.backUp(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.UNREADABLE_ROUTE)
        )
        assertThat(fileIo.opened).isEmpty()
    }

    @Test
    fun backupDeletesPartialFileWhenRouteBecomesUnreadableAfterPreflight() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val fivePoints = fivePointRouteWithPause()
        val intactBlob = RouteBlobCodec.encode(fivePoints)
        val hike = finishedHikeEntity(
            id = "mutated-after-preflight",
            distanceMeters = RouteGeometry.routeLengthMeters(fivePoints),
            routePointCount = fivePoints.size
        )
        source.db.hikeDao().insertHikeWithRoute(hike, listOf(HikeRouteChunkEntity(hike.id, 0, intactBlob)))
        fileIo.opened.clear()
        fileIo.deleted.clear()
        fileIo.onWriteOpen = {
            source.db.hikeDao().insertRouteChunks(
                listOf(HikeRouteChunkEntity(hike.id, 0, intactBlob.copyOf(intactBlob.size - 1)))
            )
        }

        val outcome = source.backup.backUp(BACKUP_URI)
        fileIo.onWriteOpen = null

        assertThat(outcome).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.UNREADABLE_ROUTE)
        )
        assertThat(fileIo.opened).containsExactly(BACKUP_URI)
        assertThat(fileIo.deleted).containsExactly(BACKUP_URI)
        assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
        assertThat(source.db.hikeDao().getHikeById(hike.id)).isEqualTo(hike)
    }

    @Test
    fun routeLessRecordAndIntactEditedHikeWithBreaksRoundTripToFreshPhone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val routeLess = finishedHikeEntity(id = "route-less", distanceMeters = 0.0, routePointCount = 0)
        source.db.hikeDao().insertHike(routeLess)

        val current = fivePointRouteWithPause()
        val original = current + RouteCoordinate(0.0103, 0.0)
        val raw = listOf(RouteCoordinate(0.0, 0.0001)) + original
        val edit = RouteEdit(
            original = RouteEdit.Original(
                distanceMeters = RouteGeometry.routeLengthMeters(original),
                dateEpochMillis = 1_780_000_000_000L
            ),
            trimStartMeters = 0.0,
            trimEndMeters = RouteGeometry.routeLengthMeters(current)
        )
        val edited = finishedHikeEntity(
            id = "edited-with-breaks",
            distanceMeters = RouteGeometry.routeLengthMeters(current),
            routePointCount = current.size,
            routeEditJson = encodeRouteEdit(edit)
        )
        source.db.hikeDao().insertHikeWithRoute(
            edited,
            RouteBlobCodec.encodeChunked(current).mapIndexed { i, blob -> HikeRouteChunkEntity(edited.id, i, blob) }
        )
        source.db.hikeDao().insertOriginalRouteChunks(
            RouteBlobCodec.encodeChunked(original)
                .mapIndexed { i, blob -> HikeOriginalRouteChunkEntity(edited.id, i, blob) }
        )
        source.db.hikeDao().insertRawRouteChunks(
            RouteBlobCodec.encodeChunked(raw).mapIndexed { i, blob -> HikeRawRouteChunkEntity(edited.id, i, blob) }
        )

        assertThat(source.backup.backUp(BACKUP_URI))
            .isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 2, photoCount = 0))

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 2, alreadyPresentCount = 0, unreadableCount = 0)
        )
        assertThat(fresh.db.hikeDao().getHikeById(routeLess.id)?.routePointCount).isEqualTo(0)
        assertThat(fresh.db.hikeDao().getRouteChunks(routeLess.id)).isEmpty()
        assertSamePortableRows(source, fresh, edited.id)
        val restoredCurrent = RouteBlobCodec.decodeChunks(
            fresh.db.hikeDao().getRouteChunks(edited.id).map { it.chunkBlob }
        )
        assertThat(restoredCurrent.map { it.boundary })
            .containsExactly(null, null, RouteBoundary.PAUSED, null, null)
            .inOrder()
    }

    @Test
    fun restoringArchiveWithOffGlobePausePointPreservesBreakAndCoherentDistance() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val damagedRoute = listOf(
            ArchivedRoutePoint(0.0, 0.0),
            ArchivedRoutePoint(0.0001, 0.0),
            ArchivedRoutePoint(91.0, 0.0, boundary = RouteBoundary.PAUSED),
            ArchivedRoutePoint(0.0101, 0.0),
            ArchivedRoutePoint(0.0102, 0.0)
        )
        val archivedHike = ArchivedHike(
            id = "received-off-globe-pause",
            title = "Paused Hike",
            distanceMeters = 33.36,
            dateEpochMillis = 1_780_000_000_000L,
            route = damagedRoute,
            originalRoute = damagedRoute,
            rawRoute = damagedRoute,
            routeEdit = LibraryArchiveCodec.encodeRouteEdit(
                RouteEdit(original = RouteEdit.Original(distanceMeters = 33.36, dateEpochMillis = 1_780_000_000_000L))
            )
        )
        val archiveBytes = ByteArrayOutputStream().apply {
            LibraryArchiveWriter(this).use { writer ->
                writer.writeManifest(LibraryArchiveManifest(createdAtEpochMillis = 0L, hikeCount = 1))
                writer.writeHike(archivedHike) { null }
                writer.writeCompletion()
            }
        }.toByteArray()
        fileIo.documents[DAMAGED_URI] = archiveBytes

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(DAMAGED_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 0, unreadableCount = 0)
        )
        val restoredHike = fresh.db.hikeDao().getHikeById(archivedHike.id)!!
        val restoredRoute = RouteBlobCodec.decodeChunks(
            fresh.db.hikeDao().getRouteChunks(archivedHike.id).map { it.chunkBlob }
        )
        assertThat(restoredHike.routePointCount).isEqualTo(4)
        assertThat(restoredRoute.map { it.latitude }).containsExactly(0.0, 0.0001, 0.0101, 0.0102).inOrder()
        assertThat(restoredRoute.map { it.boundary })
            .containsExactly(null, null, RouteBoundary.PAUSED, null)
            .inOrder()
        val walkedMeters = RouteGeometry.routeLengthMeters(restoredRoute)
        assertThat(walkedMeters).isLessThan(30.0)
        assertThat(restoredHike.distanceMeters).isWithin(1e-6).of(walkedMeters)
        assertThat(restoredHike.routeEditJson).isNull()
    }

    private fun fivePointRouteWithPause(): List<RouteCoordinate> = listOf(
        RouteCoordinate(0.0, 0.0),
        RouteCoordinate(0.0001, 0.0),
        RouteCoordinate(0.0100, 0.0, boundary = RouteBoundary.PAUSED),
        RouteCoordinate(0.0101, 0.0),
        RouteCoordinate(0.0102, 0.0)
    )

    private fun finishedHikeEntity(
        id: String,
        distanceMeters: Double,
        routePointCount: Int,
        routeEditJson: String? = null
    ) = HikeEntity(
        id = id,
        title = "Test Hike",
        customName = null,
        distanceMeters = distanceMeters,
        durationSeconds = null,
        dateEpochMillis = 1_780_000_000_000L,
        tintHex = RouteTint.DEFAULT_HEX,
        routeWidthDp = 4.0,
        routeLinePatternId = RouteLinePattern.Default.id,
        routeBorderHex = RouteBorder.NONE_HEX,
        isRecording = false,
        autoFollowEnabled = true,
        trackDescription = null,
        author = null,
        keywords = null,
        routePointCount = routePointCount,
        routeEditJson = routeEditJson
    )

    private class SeededEditedLibrary(val largeHikeId: String, val smallHikeId: String)

    private suspend fun seedEditedAndSmallLibrary(phone: Phone): SeededEditedLibrary {
        val small = seedSmallEditedTestHike(phone)
        val large = seedLargeEditedTestHike(phone)
        seedLargeEditedTestExtras(phone, large)
        return SeededEditedLibrary(largeHikeId = large.value, smallHikeId = small.value)
    }

    private suspend fun seedSmallEditedTestHike(phone: Phone): HikeId {
        val small = importFixture(phone.repository, TestFixtures.thumseeLoopFastGpxBytes(), "Small.gpx")
        phone.addPlace(small, id = "small-place", name = "Bench")
        phone.db.hikeWalkDao().insert(
            testWalk(id = "small-walk", hikeId = small.value, startedAt = 1_780_000_000_000L, distance = 1_000.0)
        )
        phone.repository.addPickedPhoto(small, SeededPhotoGenerator.generateJpeg(3)).getOrThrow()
        return small
    }

    private suspend fun seedLargeEditedTestHike(phone: Phone): HikeId {
        val large = importFixture(phone.repository, TestFixtures.thumseeLoopFastGpxBytes(), "LargeEdited.gpx")
        val current = syntheticRoute(350)
        val original = syntheticRoute(380)
        val raw = syntheticRoute(420, pausedAt = 200)
        val edit = RouteEdit(
            original = RouteEdit.Original(distanceMeters = 9_500.0, dateEpochMillis = 1_779_000_000_000L),
            trimStartMeters = 50.0,
            trimEndMeters = 8_000.0
        )
        val dao = phone.db.hikeDao()
        dao.replaceHikeWithRoute(
            dao.getHikeById(large.value)!!.copy(
                dateEpochMillis = 1_779_500_000_000L,
                routePointCount = current.size,
                routeEditJson = encodeRouteEdit(edit)
            ),
            RouteBlobCodec.encodeChunked(current).mapIndexed { i, blob -> HikeRouteChunkEntity(large.value, i, blob) }
        )
        dao.replaceOriginalRouteChunks(
            large.value,
            RouteBlobCodec.encodeChunked(original).mapIndexed { i, blob ->
                HikeOriginalRouteChunkEntity(large.value, i, blob)
            }
        )
        dao.replaceRawRouteChunks(
            large.value,
            RouteBlobCodec.encodeChunked(raw).mapIndexed { i, blob -> HikeRawRouteChunkEntity(large.value, i, blob) }
        )
        return large
    }

    private suspend fun seedLargeEditedTestExtras(phone: Phone, large: HikeId) {
        repeat(3) { index -> phone.addPlace(large, id = "large-place-$index", name = "Peak $index") }
        repeat(2) { index ->
            phone.db.hikeWalkDao().insert(
                testWalk(
                    id = "large-walk-$index",
                    hikeId = large.value,
                    startedAt = 1_780_100_000_000L + index * 1_000L,
                    distance = 4_000.0
                )
            )
        }
        phone.repository.addCameraPhoto(
            hikeId = large,
            rawBytes = SeededPhotoGenerator.generateJpeg(4),
            capturedAtEpochMillis = 1_780_000_400_000L,
            coordinate = NEAR_THUMSEE,
            placeId = "large-place-0"
        ).getOrThrow()
        phone.db.hikePhotoDao().insertAll(
            listOf(
                HikePhotoEntity(
                    id = "large-place-photo",
                    hikeId = large.value,
                    capturedAtEpochMillis = 1_780_000_450_000L,
                    isPlaceOnly = true,
                    placeId = "large-place-1"
                )
            )
        )
        phone.db.hikePhotoDao().insertPendingCommonsPhotos(
            listOf(
                testPendingCommons(large.value, "M900", 900, 500.0),
                testPendingCommons(large.value, "M901", 901, 900.0)
            )
        )
    }

    private fun syntheticRoute(count: Int, pausedAt: Int? = null): List<RouteCoordinate> = List(count) { i ->
        RouteCoordinate(
            latitude = 47.71 + i * 0.0001,
            longitude = 12.83 + i * 0.0001,
            elevationMeters = 520.0 + (i % 50),
            timestampEpochMillis = 1_780_000_000_000L + i * 1_000L,
            boundary = if (pausedAt == i) RouteBoundary.PAUSED else null
        )
    }

    private fun testWalk(id: String, hikeId: String, startedAt: Long, distance: Double) = HikeWalkEntity(
        id = id,
        hikeId = hikeId,
        startedAtEpochMillis = startedAt,
        endedAtEpochMillis = startedAt + 500_000L,
        distanceMeters = distance,
        durationSeconds = 1_200.0,
        coveredIntervalsJson = "[0.0,$distance]",
        furthestDistanceMeters = distance,
        routeDistanceMeters = distance * 2,
        endReasonId = "reachedEnd",
        routeRevision = "rev"
    )

    private fun testPendingCommons(hikeId: String, commonsId: String, pageId: Int, alongMeters: Double) =
        PendingCommonsPhotoEntity(
            hikeId = hikeId,
            commonsId = commonsId,
            pageId = pageId,
            latitude = NEAR_THUMSEE.latitude,
            longitude = NEAR_THUMSEE.longitude,
            capturedAtEpochMillis = 1_780_000_500_000L + pageId,
            thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Lake.jpg/1280px-Lake.jpg",
            creditJson = """{"author":"Hiker $pageId"}""",
            distanceAlongRouteMeters = alongMeters
        )

    private fun zipEntrySizes(zipBytes: ByteArray): Map<String, Long> {
        val sizes = LinkedHashMap<String, Long>()
        java.util.zip.ZipInputStream(ByteArrayInputStream(zipBytes)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                sizes[entry.name] = input.readAllBytes().size.toLong()
            }
        }
        return sizes
    }

    private class SeededLibrary(val styledHikeId: String, val finishedHikeIds: List<String>)

    /**
     * Three finished hikes covering every portable data kind (custom name, route style, edit
     * history with original and raw routes, surface and difficulty breakdowns, places with OSM
     * facts, a finished walk, a camera photo filed under a place and a picked photo with a
     * photo-library asset id) plus device-bound state that must stay behind: a recording draft
     * and a custom list order.
     */
    private suspend fun seedLibrary(phone: Phone): SeededLibrary {
        val repository = phone.repository
        val styled = importFixture(repository, TestFixtures.thumseeLoopFastGpxBytes(), "Styled.gpx")
        val withPlaces = importFixture(repository, TestFixtures.thumseeLoopPlacesGpxBytes(), "Places.gpx")
        val drive = importFixture(repository, TestFixtures.thumseeWalkThenDriveGpxBytes(), "Drive.gpx")
        repository.renameHike(styled, "Lakeside 🏞️ loop").getOrThrow()
        repository.updateRouteStyle(styled, RouteStyleUpdate("#D85A17", "#FFFFFFFF", 6.0, RouteLinePattern.DASHED))
            .getOrThrow()
        phone.addPlace(styled, id = "place-viewpoint", name = "View")
        repository.addCameraPhoto(
            hikeId = styled,
            rawBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = 1_780_000_100_000L,
            coordinate = NEAR_THUMSEE,
            placeId = "place-viewpoint"
        ).getOrThrow()
        repository.addPickedPhoto(
            hikeId = styled,
            bytes = SeededPhotoGenerator.generateJpeg(2),
            assetLocalIdentifier = "media-42"
        ).getOrThrow()
        seedEditHistory(phone, styled.value)
        phone.db.hikeWalkDao().insert(
            HikeWalkEntity(
                id = "walk-1",
                hikeId = styled.value,
                startedAtEpochMillis = 1_780_000_300_000L,
                endedAtEpochMillis = 1_780_000_900_000L,
                distanceMeters = 1_500.0,
                durationSeconds = 600.0,
                coveredIntervalsJson = "[0.0,1500.0]",
                furthestDistanceMeters = 1_500.0,
                routeDistanceMeters = 3_000.0,
                endReasonId = "reachedEnd",
                routeRevision = "revision-1"
            )
        )
        phone.db.hikePhotoDao().insertPendingCommonsPhotos(
            listOf(
                PendingCommonsPhotoEntity(
                    hikeId = withPlaces.value,
                    commonsId = "M123",
                    pageId = 123,
                    latitude = NEAR_THUMSEE.latitude,
                    longitude = NEAR_THUMSEE.longitude,
                    capturedAtEpochMillis = 1_780_000_200_000L,
                    thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Lake.jpg/1280px-Lake.jpg",
                    creditJson = """{"author":"A. Hiker"}""",
                    distanceAlongRouteMeters = 420.0
                )
            )
        )
        repository.createOrClaimRecordingDraft(HikeId("recording-draft"), 1_780_001_000_000L, "Draft").getOrThrow()
        repository.saveCustomHikeOrder(listOf(drive, withPlaces, styled)).getOrThrow()
        return SeededLibrary(
            styledHikeId = styled.value,
            finishedHikeIds = listOf(styled.value, withPlaces.value, drive.value)
        )
    }

    /** An edited hike: its pre-edit original, its raw recording, the edit record, and trail breakdowns. */
    private suspend fun seedEditHistory(phone: Phone, hikeId: String) {
        val dao = phone.db.hikeDao()
        val route = RouteBlobCodec.decodeChunks(dao.getRouteChunks(hikeId).map { it.chunkBlob })
        val raw = route + RouteCoordinate(47.7195, 12.8309, 540.0, 1_780_000_200_000L, boundary = RouteBoundary.PAUSED)
        dao.replaceOriginalRouteChunks(
            hikeId,
            RouteBlobCodec.encodeChunked(route.reversed()).mapIndexed { i, blob ->
                HikeOriginalRouteChunkEntity(hikeId, i, blob)
            }
        )
        dao.replaceRawRouteChunks(
            hikeId,
            RouteBlobCodec.encodeChunked(raw).mapIndexed { i, blob -> HikeRawRouteChunkEntity(hikeId, i, blob) }
        )
        val edit = RouteEdit(
            original = RouteEdit.Original(distanceMeters = 4_321.0, dateEpochMillis = 1_779_000_000_000L),
            trimStartMeters = 10.0,
            trimEndMeters = 3_000.0
        )
        dao.updateHike(dao.getHikeById(hikeId)!!.copy(routeEditJson = encodeRouteEdit(edit)))
        dao.updateTrailBreakdowns(
            hikeId,
            encodeBreakdownMeters(mapOf("paved" to 1_200.0, "gravel" to 800.0)),
            encodeBreakdownMeters(mapOf("T2" to 2_000.0))
        )
    }

    private suspend fun Phone.addPlace(hikeId: HikeId, id: String, name: String, osm: TrailPlaceOsm? = null) {
        repository.addPlace(
            hikeId,
            TrailPoint(id = id, hikeId = hikeId, coordinate = NEAR_THUMSEE, name = name, osm = osm)
        )
            .getOrThrow()
    }

    private suspend fun assertSamePortableRows(source: Phone, fresh: Phone, hikeId: String) {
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
    }

    private suspend fun importFixture(repository: OfflineFirstHikeRepository, bytes: ByteArray, name: String): HikeId =
        (repository.importGpxBytes(bytes, name) as GpxImportResult.Success).importedHikes.single().id

    private fun restoreFailure(reason: LibraryBackupFailure) =
        LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, reason)

    private fun TestScope.newPhone(
        dispatcher: CoroutineDispatcher,
        applicationScope: CoroutineScope = backgroundScope,
        libraryStorage: LibraryStorage = LibraryStorage.Durable
    ): Phone = Phone(context, dispatcher, fileIo, applicationScope, libraryStorage).also(phones::add)

    private fun ZipOutputStream.copyEntriesFrom(zipBytes: ByteArray) {
        java.util.zip.ZipInputStream(ByteArrayInputStream(zipBytes)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                putNextEntry(ZipEntry(entry.name))
                write(input.readAllBytes())
                closeEntry()
            }
        }
    }

    /** One simulated install: its own portable and local databases and photo folder. */
    private class Phone(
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
    private class InMemoryLibraryArchiveFileIo : LibraryArchiveFileIo {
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

    private companion object {
        const val BACKUP_URI = "content://picked/backup.zip"
        const val FIRST_BACKUP_URI = "content://picked/first.zip"
        const val DAMAGED_URI = "content://picked/damaged.zip"
        const val GPX_URI = "content://picked/hike.gpx"
        const val NEWER_URI = "content://picked/newer.zip"
        const val COLLIDING_PLACE_ID = "place-by-the-lake"
        val NEAR_THUMSEE = GeoCoordinate(47.7185, 12.8318)
    }
}
