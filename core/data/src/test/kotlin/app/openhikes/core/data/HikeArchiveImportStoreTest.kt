package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.photos.HikeArchiveTooLargeException
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsPhotoRefetchOutcome
import app.openhikes.core.model.CommonsPictureAnswer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeElevationFill
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.testing.FakeCommonsPhotoRefetchSource
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.isOwn
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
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
    fun aDrawnSeaLevelRouteKeepsItsHeightsThroughAPhotoArchive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val route = listOf(
            RouteCoordinate(47.60, 12.80, elevationMeters = 0.0),
            RouteCoordinate(47.61, 12.81, elevationMeters = 0.0),
            RouteCoordinate(47.62, 12.82, elevationMeters = 0.0, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.63, 12.83, elevationMeters = 0.0)
        )
        val saved = source.repo.saveDrawnTrail(
            title = "Tidal Flats",
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            route = route,
            madeOnEpochMillis = FIXTURE_START_MILLIS
        ).getOrThrow()
        source.repo.addCameraPhoto(
            hikeId = saved.id,
            rawBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = FIXTURE_START_MILLIS,
            coordinate = route.first().coordinate
        ).getOrThrow()
        val original = checkNotNull(source.repo.observeHike(saved.id).first())

        assertThat(original.route.map { it.elevationMeters }).containsExactly(0.0, 0.0, 0.0, 0.0)
        assertThat(source.exportGpx(saved.id)).contains("<ele>0.00</ele>")
        val target = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to source.exportArchive(saved.id)))
        val restored = target.singleRestoredHike(target.repo.importGpxUri(ARCHIVE_URI))

        assertThat(restored.route.map { it.elevationMeters }).containsExactly(0.0, 0.0, 0.0, 0.0)
        assertThat(restored.route[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(HikeElevationFill.canFill(restored)).isFalse()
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
    fun interruptedAfterEitherUnanchoredPhotoBeforeCreditsLeavesNothingBehind() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        for (seed in 1..2) {
            source.insertCommonsPhoto(
                hikeId = hikeId,
                id = "commons-$seed",
                seed = seed,
                coordinate = null,
                author = "Bavarian Hiker",
                license = THUMSEE_LICENSE
            )
        }
        val archive = source.exportArchive(hikeId)
        // The builder writes GPX, both photos, then credits. Cut just before each next local header.
        val raw = String(archive.bytes, Charsets.ISO_8859_1)
        for (name in listOf("Photos/photo-2.jpeg", "Credits.txt")) {
            val cut = raw.lastIndexOf("PK\u0003\u0004", raw.indexOf("/$name"))
            check(cut > 0)
            val interrupted = archive.copy(bytes = archive.bytes.copyOf(cut))
            val device = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to interrupted))

            val result = device.repo.importGpxUri(ARCHIVE_URI)

            assertThat(result).isEqualTo(GpxImportResult.Failure(GpxImportFailure.UNREADABLE))
            assertThat(device.repo.hikes.first()).isEmpty()
            assertThat(device.photosDir.walkTopDown().filter { it.isFile }.toList()).isEmpty()
            assertThat(device.stagingLeftovers()).isEmpty()
        }
    }

    @Test
    fun commonsCreditsSurviveARestoreAndTheNextShareWhetherOrNotAPhotoIsAnchored() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        val anchored = source.insertCommonsPhoto(
            hikeId = hikeId,
            id = "commons-anchored",
            seed = 21,
            coordinate = GeoCoordinate(47.719474, 12.830948),
            author = "Bavarian Hiker",
            license = THUMSEE_LICENSE
        )
        val unanchored = source.insertCommonsPhoto(
            hikeId = hikeId,
            id = "commons-unanchored",
            seed = 22,
            coordinate = null,
            author = null,
            license = HikePhotoLicense(
                name = "CC0",
                url = "https://creativecommons.org/publicdomain/zero/1.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Lake_Shore.jpg",
                fileSha1 = "0123456789abcdef0123456789abcdef01234567"
            )
        )
        val own = source.repo.addPickedPhoto(
            hikeId = hikeId,
            bytes = SeededPhotoGenerator.generateJpeg(23),
            assetLocalIdentifier = null,
            fallbackCoordinate = null,
            placeId = null
        ).getOrThrow()
        // Robolectric encodes every seeded picture alike; a distinct tail tells the three files apart.
        File(source.photosDir, own.fileName).appendBytes(byteArrayOf(23))
        val firstShare = source.exportArchive(hikeId)

        val restoredDevice = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to firstShare))
        val restored = restoredDevice.singleRestoredHike(restoredDevice.repo.importGpxUri(ARCHIVE_URI))

        assertThat(restored.photos).hasSize(3)
        val byBytes = restored.photos.associateBy { restoredDevice.repo.readPhotoBytes(it)!!.toList() }
        val restoredAnchored = byBytes.getValue(source.repo.readPhotoBytes(anchored)!!.toList())
        assertThat(restoredAnchored.coordinate).isEqualTo(anchored.coordinate)
        assertThat(restoredAnchored.importedAuthorName).isEqualTo("Bavarian Hiker")
        assertThat(restoredAnchored.license).isEqualTo(anchored.license)
        assertThat(restoredAnchored.isOwn).isFalse()
        val restoredUnanchored = byBytes.getValue(source.repo.readPhotoBytes(unanchored)!!.toList())
        assertThat(restoredUnanchored.coordinate).isNull()
        assertThat(restoredUnanchored.importedAuthorName).isNull()
        assertThat(restoredUnanchored.license).isEqualTo(unanchored.license)
        assertThat(restoredUnanchored.isOwn).isFalse()
        val restoredOwn = byBytes.getValue(source.repo.readPhotoBytes(own)!!.toList())
        assertThat(restoredOwn.license to restoredOwn.importedAuthorName).isEqualTo(null to null)
        assertThat(restoredOwn.isOwn).isTrue()

        val secondShare = restoredDevice.exportArchive(restored.id)
        assertThat(creditsByPhotoBytes(secondShare.bytes)).isEqualTo(creditsByPhotoBytes(firstShare.bytes))
        assertThat(creditsByPhotoBytes(secondShare.bytes).values).containsExactly(
            "Photo by Bavarian Hiker · CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/) · " +
                "https://commons.wikimedia.org/wiki/File:Thumsee.jpg",
            "Photo by Unknown author · CC0 (https://creativecommons.org/publicdomain/zero/1.0/) · " +
                "https://commons.wikimedia.org/wiki/File:Lake_Shore.jpg"
        )
    }

    @Test
    fun restoreCancelledAfterItsRowsCommitKeepsThePhotoFilesTheyReference() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val localStateWrite = LocalStateWriteGate()
        val restoredDevice = newDevice(
            dispatcher,
            documents = mapOf(ARCHIVE_URI to newDevice(dispatcher).exportArchiveWithAPhoto()),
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

    /** Android ends the app without a word, so the import never came to delete its copy of the photos. */
    @Test
    fun whatAnEndedImportStagedGoesAtTheNextLaunch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val documents = mapOf(ARCHIVE_URI to newDevice(dispatcher).exportArchiveWithAPhoto())
        val archiveRead = ArchiveReadGate()
        val ended = newDevice(dispatcher, documents, archiveRead = archiveRead)
        backgroundScope.launch { ended.repo.importGpxUri(ARCHIVE_URI) }
        archiveRead.reached.await()
        assertThat(ended.stagingLeftovers()).hasSize(1)

        val next = newDevice(dispatcher, documents)
        next.stagingManager.sweepAbandoned()

        assertThat(next.stagingLeftovers()).isEmpty()
    }

    /** A file shared with OpenHikes can open the app straight into its import, ahead of the launch's sweep. */
    @Test
    fun anImportAheadOfTheLaunchsSweepClearsTheLeftoversAndKeepsItsOwnFiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val documents = mapOf(ARCHIVE_URI to newDevice(dispatcher).exportArchiveWithAPhoto())
        val archiveRead = ArchiveReadGate()
        val device = newDevice(dispatcher, documents, archiveRead = archiveRead)
        val leftBehind = device.plantStagingLeftover()

        val import = async { device.repo.importGpxUri(ARCHIVE_URI) }
        archiveRead.reached.await()
        val underWay = device.stagingLeftovers()
        assertThat(underWay).hasSize(1)
        assertThat(underWay).doesNotContain(leftBehind)
        device.stagingManager.sweepAbandoned()
        assertThat(device.stagingLeftovers()).isEqualTo(underWay)
        archiveRead.release.complete(Unit)

        val photo = device.singleRestoredHike(import.await()).photos.single()
        assertThat(device.repo.hasPhotoFile(photo)).isTrue()
        assertThat(device.stagingLeftovers()).isEmpty()
    }

    @Test
    fun archiveListingMorePlacesThanTheArchiveBoundIsRefusedRatherThanCut() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        // A Save with Photos needs at least one original; the places are what this test crowds.
        val archive = newDevice(dispatcher).exportArchiveWithAPhoto()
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
        val archive = newDevice(dispatcher).exportArchiveWithAPhoto()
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
    fun isolatedPointsAcrossPausesInOneOrMoreTracksLeaveNoHikeOrPhotos() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = newDevice(dispatcher).exportArchiveWithAPhoto()
        val isolated = """
            <trk>
                <trkseg><trkpt lat="47.718598" lon="12.831420"/></trkseg>
                <trkseg><trkpt lat="47.72" lon="12.84"/></trkseg>
            </trk>
        """.trimIndent()
        for (tracks in listOf(isolated, isolated + isolated)) {
            val bytes = rewriteGpx(archive.bytes) { gpx ->
                gpx.substringBefore("<trk>") + tracks + gpx.substringAfter("</trk>")
            }
            val device = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to archive.copy(bytes = bytes)))

            val result = device.repo.importGpxUri(ARCHIVE_URI)

            assertThat(result).isEqualTo(GpxImportResult.Failure(GpxImportFailure.TOO_SHORT))
            assertThat(device.portableDb.hikeDao().getAllFinishedHikes()).isEmpty()
            assertThat(device.portableDb.hikePhotoDao().getAll()).isEmpty()
            assertThat(device.photosDir.walkTopDown().filter { it.isFile }.toList()).isEmpty()
            assertThat(device.stagingLeftovers()).isEmpty()
        }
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

    @Test
    fun roundTrips250kTimestampedPointsAndExact64MiBPhotoAcrossSaveAndShare() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val route = List(250_000) { index ->
            RouteCoordinate(
                latitude = 47.7180 + index * 0.000001,
                longitude = 12.8310 + index * 0.000001,
                elevationMeters = 540.0 + (index % 50),
                timestampEpochMillis = FIXTURE_START_MILLIS + index * 1_000L
            )
        }
        val saved = source.repo.saveDrawnTrail(
            title = "Long Timestamped Trail",
            distanceMeters = 45_000.0,
            route = route,
            madeOnEpochMillis = FIXTURE_START_MILLIS
        ).getOrThrow()
        val baseJpeg = SeededPhotoGenerator.generateJpeg(6)
        val exact64MiB = baseJpeg + ByteArray(HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES.toInt() - baseJpeg.size)
        val photo = source.repo.addCameraPhoto(
            hikeId = saved.id,
            rawBytes = baseJpeg,
            capturedAtEpochMillis = FIXTURE_START_MILLIS + 60_000L,
            coordinate = GeoCoordinate(47.7185, 12.8318)
        ).getOrThrow()
        File(source.photosDir, photo.fileName).writeBytes(exact64MiB)

        val savedArchive = source.exportArchive(saved.id)
        val sharedFile = source.repo.prepareShareFile(saved.id, HikeExportFormat.PHOTO_ARCHIVE).getOrThrow()
        val sharedArchive = GpxFilePayload(fileName = sharedFile.displayName, bytes = sharedFile.file.readBytes())

        for ((index, payload) in listOf(savedArchive, sharedArchive).withIndex()) {
            val uri = "content://downloads/roundtrip-$index.zip"
            val restoredDevice = newDevice(dispatcher, documents = mapOf(uri to payload))
            val restored = restoredDevice.singleRestoredHike(restoredDevice.repo.importGpxUri(uri))
            assertThat(restored.route).hasSize(250_000)
            assertThat(restored.route.first().timestampEpochMillis).isEqualTo(FIXTURE_START_MILLIS)
            assertThat(restored.route.last().timestampEpochMillis).isEqualTo(FIXTURE_START_MILLIS + 249_999_000L)
            val restoredPhoto = restored.photos.single()
            assertThat(restoredPhoto.isPlaceOnly).isFalse()
            assertThat(restoredDevice.repo.readPhotoBytes(restoredPhoto)?.size)
                .isEqualTo(HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES.toInt())
        }
    }

    @Test
    fun roundTripsAggregateAndCreditsBoundaryOnSaveAndShareWhileRefusingOneByteOver() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        val commons = HikePhoto(
            id = "commons-boundary",
            hikeId = hikeId,
            capturedAtEpochMillis = FIXTURE_START_MILLIS + 9_000L,
            coordinate = GeoCoordinate(47.719474, 12.830948),
            importedAuthorName = "Boundary Photographer",
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Boundary.jpg"
            )
        )
        source.photoStore.writeOriginal(commons.id, SeededPhotoGenerator.generateJpeg(11), "jpeg").getOrThrow()
        source.portableDb.hikePhotoDao().insert(commons.toEntity())

        val exactTotal = uncompressedBytes(source.exportArchive(hikeId).bytes)
        val exactLimits = HikeArchiveLimits(maxTotalBytes = exactTotal)
        source.repo.singleHikeArchiveLimits = exactLimits
        val exactSaved = source.exportArchive(hikeId)
        val exactShared = source.repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).getOrThrow()

        val restoredDevice = newDevice(
            dispatcher,
            documents = mapOf(
                "content://downloads/exact-save.zip" to exactSaved,
                "content://downloads/exact-share.zip" to GpxFilePayload(
                    fileName = exactShared.displayName,
                    bytes = exactShared.file.readBytes()
                )
            )
        )
        restoredDevice.repo.singleHikeArchiveLimits = exactLimits
        for (uri in listOf("content://downloads/exact-save.zip", "content://downloads/exact-share.zip")) {
            val restored = restoredDevice.singleRestoredHike(restoredDevice.repo.importGpxUri(uri))
            assertThat(restored.photos).hasSize(1)
        }

        source.repo.singleHikeArchiveLimits = HikeArchiveLimits(maxTotalBytes = exactTotal - 1L)
        assertThat(source.repo.exportHikeArchiveToUri(hikeId, EXPORT_URI).exceptionOrNull())
            .isInstanceOf(HikeArchiveTooLargeException::class.java)
        assertThat(source.repo.prepareShareFile(hikeId, HikeExportFormat.PHOTO_ARCHIVE).exceptionOrNull())
            .isInstanceOf(HikeArchiveTooLargeException::class.java)
    }

    @Test
    fun aRestrictedLegacyWaypointKeepsItsMarkerWithoutRestoringThePhotoAsPersonal() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val archive = newDevice(dispatcher).exportArchiveWithAPhoto()
        for (label in listOf("CC BY-NC-SA 3.0 IGO", "GFDL", "GFDL 1.2", "All rights reserved")) {
            val restricted = rewriteGpx(archive.bytes) { gpx ->
                val description = "<desc>Photo by Ridge Club · $label</desc>"
                gpx.replace("<name>Photo</name>", "<name>Photo</name>$description")
            }
            val target = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to archive.copy(bytes = restricted)))
            val result = target.repo.importGpxUri(ARCHIVE_URI)
            val marker = target.singleRestoredHike(result).photos.single()
            assertThat((result as GpxImportResult.Success).photosLeftOut).isEqualTo(1)
            assertThat(marker.isPlaceOnly).isTrue()
            assertThat(marker.importedAuthorName).isEqualTo("Ridge Club")
            assertThat(target.repo.readPhotoBytes(marker)).isNull()
        }
    }

    @Test
    fun iosCreditsBlockRestoresAnUnanchoredCopyAndATamperedOneIsNotTakenForTheHikersOwn() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        val commons = source.insertCommonsPhoto(
            hikeId = hikeId,
            id = "commons-ios",
            seed = 31,
            coordinate = null,
            author = "Wanderin",
            license = THUMSEE_LICENSE
        )
        val archive = source.exportArchive(hikeId)
        val path = creditsTextOf(archive.bytes).substringBefore(" — ")
        fun iosArchive(page: String) = replaceCredits(
            archive.bytes,
            "$path\nFoto von Wanderin · CC BY-SA 4.0\n$page\nhttps://creativecommons.org/licenses/by-sa/4.0/\n"
        )
        val restoredDevice = newDevice(
            dispatcher,
            documents = mapOf(
                "content://downloads/ios.zip" to archive.copy(bytes = iosArchive(THUMSEE_LICENSE.sourceUrl)),
                "content://downloads/tampered.zip" to
                    archive.copy(bytes = iosArchive("https://example.org/wiki/File:Thumsee.jpg"))
            )
        )

        val iosResult = restoredDevice.repo.importGpxUri("content://downloads/ios.zip")
        val fromIos = restoredDevice.singleRestoredHike(iosResult)
        assertThat((iosResult as GpxImportResult.Success).photosLeftOut).isEqualTo(0)
        val photo = fromIos.photos.single()
        assertThat(photo.importedAuthorName).isEqualTo("Wanderin")
        assertThat(photo.license).isEqualTo(commons.license)
        assertThat(restoredDevice.repo.readPhotoBytes(photo)).isEqualTo(source.repo.readPhotoBytes(commons))

        val tamperedResult = restoredDevice.repo.importGpxUri("content://downloads/tampered.zip")
        val tampered = restoredDevice.singleRestoredHike(tamperedResult)
        assertThat(tampered.photos).isEmpty()
        // Left out, and counted, so the hiker is told rather than finding one photo fewer.
        assertThat((tamperedResult as GpxImportResult.Success).photosLeftOut).isEqualTo(1)
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun japaneseIosCreditsSurviveRestoreAndReshareOnAnEnglishPhone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        val anchored = GeoCoordinate(47.719474, 12.830948)
        val cases = listOf(anchored to "Aki", null to "ユキ", anchored to null, null to null)
        val originals = cases.mapIndexed { index, (coordinate, _) ->
            source.insertCommonsPhoto(
                hikeId = hikeId,
                id = "japanese-ios-$index",
                seed = 60 + index,
                coordinate = coordinate,
                author = "Original $index",
                license = THUMSEE_LICENSE
            )
        }
        val archive = source.exportArchive(hikeId)
        val iosCredits = creditsTextOf(archive.bytes).lineSequence()
            .filter(String::isNotBlank)
            .joinToString("\n\n") { line ->
                val path = line.substringBefore(" — ")
                val index = line.substringAfter("Photo by Original ").substringBefore(" · ").toInt()
                val author = cases[index].second
                val notice = if (author == null) "写真" else "写真: $author"
                "$path\n$notice · CC BY-SA 4.0\n${THUMSEE_LICENSE.sourceUrl}\n${THUMSEE_LICENSE.url}"
            }
        val fromIos = archive.copy(bytes = replaceCredits(archive.bytes, iosCredits))
        val restoredDevice = newDevice(dispatcher, documents = mapOf(ARCHIVE_URI to fromIos))
        val restored = restoredDevice.singleRestoredHike(restoredDevice.repo.importGpxUri(ARCHIVE_URI))
        assertThat(restored.photos).hasSize(cases.size)
        val byBytes = restored.photos.associateBy { restoredDevice.repo.readPhotoBytes(it)!!.toList() }
        val reexported = creditsByPhotoBytes(restoredDevice.exportArchive(restored.id).bytes)
        originals.zip(cases).forEach { (original, expected) ->
            val bytes = source.repo.readPhotoBytes(original)!!.toList()
            val photo = byBytes.getValue(bytes)
            val (coordinate, author) = expected
            assertThat(photo.coordinate).isEqualTo(coordinate)
            assertThat(photo.importedAuthorName).isEqualTo(author)
            assertThat(photo.license).isEqualTo(THUMSEE_LICENSE)
            assertThat(photo.isOwn).isFalse()
            assertThat(reexported.getValue(bytes)).isEqualTo(
                "Photo by ${author ?: "Unknown author"} · CC BY-SA 4.0 (${THUMSEE_LICENSE.url}) · " +
                    THUMSEE_LICENSE.sourceUrl
            )
        }
    }

    @Test
    fun aRestoredCommonsCopyWhoseFileGoesMissingIsAskedForAgainByTheCreditItCameBackWith() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newDevice(dispatcher)
        val hikeId = source.importPlacesFixture()
        val sha1 = "0123456789abcdef0123456789abcdef01234567"
        val commons = source.insertCommonsPhoto(
            hikeId = hikeId,
            id = "commons-refetch",
            seed = 41,
            coordinate = null,
            author = "Bavarian Hiker",
            license = THUMSEE_LICENSE.copy(fileSha1 = sha1)
        )
        val archive = source.exportArchive(hikeId)
        val path = creditsTextOf(archive.bytes).substringBefore(" — ")
        val fromIos = replaceCredits(
            archive.bytes,
            "$path\nPhoto by Bavarian Hiker · CC BY-SA 4.0\n${THUMSEE_LICENSE.sourceUrl}\n"
        )
        val restoredDevice = newDevice(
            dispatcher,
            documents = mapOf(
                "content://downloads/android.zip" to archive,
                "content://downloads/ios.zip" to archive.copy(bytes = fromIos)
            )
        )
        val commonsSource = FakeCommonsPhotoRefetchSource()
        val refetch = DefaultCommonsPhotoRefetchRepository(
            source = commonsSource,
            hikePhotoDao = restoredDevice.portableDb.hikePhotoDao(),
            photoStore = restoredDevice.photoStore,
            applicationScope = backgroundScope,
            ioDispatcher = dispatcher
        )
        suspend fun restoredWithoutItsFile(uri: String): HikePhoto {
            val photo = restoredDevice.singleRestoredHike(restoredDevice.repo.importGpxUri(uri)).photos.single()
            restoredDevice.photoStore.deleteFiles(photo)
            assertThat(restoredDevice.repo.hasPhotoFile(photo)).isFalse()
            return photo
        }

        // An Android archive carries the SHA-1, so Try Again asks for that very revision.
        val fromAndroid = restoredWithoutItsFile("content://downloads/android.zip")
        commonsSource.defaultAnswer = CommonsPictureAnswer.Picture(source.repo.readPhotoBytes(commons)!!)
        assertThat(refetch.refetch(fromAndroid)).isEqualTo(CommonsPhotoRefetchOutcome.Restored)
        assertThat(commonsSource.askedCopies.last())
            .isEqualTo(CommonsCopy("Thumsee.jpg", sha1, "Bavarian Hiker", "CC BY-SA 4.0"))
        assertThat(restoredDevice.repo.hasPhotoFile(fromAndroid)).isTrue()

        // An iOS archive carries no SHA-1: the copy is matched by its author and license, and is
        // refused once Commons credits the file differently.
        val fromIosPhoto = restoredWithoutItsFile("content://downloads/ios.zip")
        commonsSource.defaultAnswer = CommonsPictureAnswer.Refused
        assertThat(refetch.refetch(fromIosPhoto)).isEqualTo(CommonsPhotoRefetchOutcome.GoneFromCommons)
        val iosCopy = commonsSource.askedCopies.last()
        assertThat(iosCopy).isEqualTo(CommonsCopy("Thumsee.jpg", null, "Bavarian Hiker", "CC BY-SA 4.0"))
        val commonsCredit = CommonsPhotoCredit(
            author = "Bavarian Hiker",
            license = CommonsPhotoLicense(name = "CC BY-SA 4.0", sourceUrl = THUMSEE_LICENSE.sourceUrl)
        )
        assertThat(iosCopy.revisionOf(commonsCredit)).isEqualTo(CommonsCopy.Revision.Current)
        assertThat(iosCopy.revisionOf(commonsCredit.copy(author = "Someone Else")))
            .isEqualTo(CommonsCopy.Revision.Unlike)
    }

    private fun newDevice(
        dispatcher: CoroutineDispatcher,
        documents: Map<String, GpxFilePayload> = emptyMap(),
        localStateWrite: LocalStateWriteGate? = null,
        archiveRead: ArchiveReadGate? = null
    ): TestDevice = TestDevice(dispatcher, documents, localStateWrite, archiveRead).also(devices::add)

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

    /** Holds an import whose photos are staged, and not yet in the library, until [release]. */
    private class ArchiveReadGate {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        suspend fun hold() {
            reached.complete(Unit)
            release.await()
        }
    }

    /** One install of the app: its own databases, photo folder, and documents the picker can hand over. */
    private class TestDevice(
        dispatcher: CoroutineDispatcher,
        documents: Map<String, GpxFilePayload>,
        localStateWrite: LocalStateWriteGate?,
        archiveRead: ArchiveReadGate?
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
        private val archivesDir = File(context.cacheDir, PhotoStagingManager.ARCHIVES_DIR_NAME)
        val stagingManager = PhotoStagingManager(context, dispatcher)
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

                    override suspend fun <T> stream(uriString: String, consume: (InputStream) -> T): T? =
                        super.stream(uriString, consume).also { if (it is GpxParseResult<*>) archiveRead?.hold() }
                },
                bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                    override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
                },
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                clock = TestClock(RESTORE_NOW_MILLIS),
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher,
                photoStagingManager = stagingManager
            )
        }

        suspend fun importPlacesFixture(): HikeId {
            val result = repo.importGpxBytes(
                bytes = TestFixtures.thumseeLoopPlacesGpxBytes(),
                fileName = "${TestFixtures.THUMSEE_LOOP_PLACES_NAME}.gpx"
            ) as GpxImportResult.Success
            return result.importedHikes.single().id
        }

        suspend fun exportArchiveWithAPhoto(): GpxFilePayload {
            val hikeId = importPlacesFixture()
            repo.addCameraPhoto(
                hikeId = hikeId,
                rawBytes = SeededPhotoGenerator.generateJpeg(5),
                capturedAtEpochMillis = FIXTURE_START_MILLIS + 5_000L,
                coordinate = GeoCoordinate(47.718598, 12.831420)
            ).getOrThrow()
            return exportArchive(hikeId)
        }

        suspend fun exportArchive(hikeId: HikeId): GpxFilePayload {
            repo.exportHikeArchiveToUri(hikeId, EXPORT_URI).getOrThrow()
            return GpxFilePayload(
                fileName = "Thumsee Loop.zip",
                bytes = fileIo.writtenArchiveByUri.getValue(EXPORT_URI)
            )
        }

        suspend fun exportGpx(hikeId: HikeId): String = repo.saveGpx(hikeId, fileIo)

        @Suppress("LongParameterList")
        suspend fun insertCommonsPhoto(
            hikeId: HikeId,
            id: String,
            seed: Int,
            coordinate: GeoCoordinate?,
            author: String?,
            license: HikePhotoLicense
        ): HikePhoto {
            val photo = HikePhoto(
                id = id,
                hikeId = hikeId,
                capturedAtEpochMillis = FIXTURE_START_MILLIS + seed * 1_000L,
                coordinate = coordinate,
                importedAuthorName = author,
                license = license
            )
            val bytes = SeededPhotoGenerator.generateJpeg(seed) + byteArrayOf(seed.toByte())
            photoStore.writeOriginal(photo.id, bytes, "jpeg").getOrThrow()
            portableDb.hikePhotoDao().insert(photo.toEntity())
            return photo
        }

        suspend fun singleRestoredHike(result: GpxImportResult): Hike {
            assertThat(result).isInstanceOf(GpxImportResult.Success::class.java)
            val summary = (result as GpxImportResult.Success).importedHikes.single()
            return requireNotNull(repo.observeHike(summary.id).first())
        }

        fun plantStagingLeftover(): File = File(archivesDir, "ended/photo-0").apply {
            checkNotNull(parentFile).mkdirs()
            writeText("x")
        }

        fun stagingLeftovers(): List<File> = archivesDir.walkTopDown().filter { it.isFile }.toList()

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
        val THUMSEE_LICENSE = HikePhotoLicense(
            name = "CC BY-SA 4.0",
            url = "https://creativecommons.org/licenses/by-sa/4.0/",
            sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee.jpg"
        )
    }
}

private fun creditsTextOf(zipBytes: ByteArray): String = ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
    generateSequence { zis.nextEntry }.first { it.name.endsWith("/Credits.txt") }
    zis.readBytes().decodeToString()
}

/** [zipBytes] as iOS writes it: no `Credits.json`, and [creditsText] as its `Credits.txt`. */
private fun replaceCredits(zipBytes: ByteArray, creditsText: String): ByteArray {
    val withoutData = rewriteZip(zipBytes) { name -> !name.endsWith("/Credits.json") }
    val out = ByteArrayOutputStream()
    ZipInputStream(ByteArrayInputStream(withoutData)).use { input ->
        ZipOutputStream(out).use { output ->
            for (entry in generateSequence { input.nextEntry }) {
                output.putNextEntry(ZipEntry(entry.name))
                val bytes = input.readBytes()
                output.write(if (entry.name.endsWith("/Credits.txt")) creditsText.encodeToByteArray() else bytes)
                output.closeEntry()
            }
        }
    }
    return out.toByteArray()
}

/** Each credited photo's `Credits.txt` line (without its file name), keyed by the photo's bytes. */
private fun creditsByPhotoBytes(zipBytes: ByteArray): Map<List<Byte>, String> {
    val entries = LinkedHashMap<String, ByteArray>()
    ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null) {
            entries[entry.name] = zis.readBytes()
            entry = zis.nextEntry
        }
    }
    val credits = entries.entries.single { it.key.endsWith("/Credits.txt") }
    val stem = credits.key.substringBeforeLast('/')
    return credits.value.decodeToString().lines().filter { it.isNotBlank() }.associate { line ->
        val path = line.substringBefore(" — ")
        entries.getValue("$stem/$path").toList() to line.substringAfter(" — ")
    }
}

private fun uncompressedBytes(zipBytes: ByteArray): Long {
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
