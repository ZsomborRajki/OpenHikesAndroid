package app.openhikes.core.common.backup

import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteEdit
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryArchiveWriterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rejectsLargeEditedHikeExceedingStandard64MiBRecordLimitWithoutWritingCompletion() {
        fun points(count: Int) = List(count) { index ->
            ArchivedRoutePoint(
                latitude = 47.718512345 + index * 0.00000123,
                longitude = 12.831812345 + index * 0.00000123,
                elevationMeters = 512.345 + (index % 100) * 0.17,
                timestampEpochMillis = 1_780_000_000_000L + index * 1_000L
            )
        }
        val edited = ArchivedHike(
            id = "large-edited",
            title = "Large Edited",
            distanceMeters = 50_000.0,
            dateEpochMillis = 1_780_000_000_000L,
            route = points(300_000),
            originalRoute = points(350_000),
            rawRoute = points(350_000)
        )
        val out = ByteArrayOutputStream()

        val result = LibraryArchiveWriter(out).use { writer ->
            assertThat(writer.writeManifest(manifest(hikeCount = 1))).isNull()
            assertThat(writer.writeHike(edited) { null })
                .isEqualTo(LibraryArchiveHikeWriteResult.Failure(LibraryBackupFailure.TOO_LARGE))
            writer.writeCompletion()
        }

        assertThat(result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.TOO_LARGE))
        assertThat(entryNames(out.toByteArray())).doesNotContain(LibraryArchiveLayout.COMPLETION_FILE_NAME)
        assertThat(LibraryArchiveReader.read(ByteArrayInputStream(out.toByteArray()), tempFolder.newFolder("read")))
            .isEqualTo(LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE))
    }

    @Test
    fun enforcesRecordAndTotalLimitsAtExactBoundariesWithEditedAndSmallHikes() {
        val largeEdited = largeEditedHike()
        val small = smallHike()
        val photoPayload = byteArrayOf(10, 20, 30, 40, 50)
        val baseline = writeArchive(
            hikes = listOf(largeEdited, small),
            limits = LibraryArchiveLimits(),
            photoBytes = { photoPayload }
        )
        assertThat(baseline.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 2, photoCount = 2))
        val entrySizes = entryUncompressedSizes(baseline.bytes)
        val largeRecordBytes = entrySizes.getValue("hikes/1/hike.json")
        val totalBytes = entrySizes.values.sum()

        val exactRecordLimits = LibraryArchiveLimits(maxHikeRecordBytes = largeRecordBytes)
        val atRecord = writeArchive(listOf(largeEdited, small), exactRecordLimits) { photoPayload }
        assertThat(atRecord.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 2, photoCount = 2))
        val stagedAtRecord = readArchive(atRecord.bytes, exactRecordLimits) as LibraryArchiveReadResult.Staged
        assertThat(stagedAtRecord.hikes).hasSize(2)
        val decodedEdited = stagedAtRecord.hikes[0].recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
        assertThat(LibraryArchiveSanitizer.sanitize(decodedEdited, exactRecordLimits)).isEqualTo(largeEdited)
        val decodedSmall = stagedAtRecord.hikes[1].recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
        assertThat(LibraryArchiveSanitizer.sanitize(decodedSmall, exactRecordLimits)).isEqualTo(small)

        val overRecordLimits = LibraryArchiveLimits(maxHikeRecordBytes = largeRecordBytes - 1)
        for (order in listOf(listOf(largeEdited, small), listOf(small, largeEdited))) {
            val overRecord = writeArchive(order, overRecordLimits) { photoPayload }
            assertThat(overRecord.result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.TOO_LARGE))
            assertThat(entryNames(overRecord.bytes)).doesNotContain(LibraryArchiveLayout.COMPLETION_FILE_NAME)
        }

        val exactTotalLimits = LibraryArchiveLimits(maxTotalBytes = totalBytes)
        val atTotal = writeArchive(listOf(largeEdited, small), exactTotalLimits) { photoPayload }
        assertThat(atTotal.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 2, photoCount = 2))
        val stagedAtTotal = readArchive(atTotal.bytes, exactTotalLimits)
        assertThat(stagedAtTotal).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)

        val overTotalLimits = LibraryArchiveLimits(maxTotalBytes = totalBytes - 1)
        val overTotal = writeArchive(listOf(largeEdited, small), overTotalLimits) { photoPayload }
        assertThat(overTotal.result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.TOO_LARGE))
        assertThat(entryNames(overTotal.bytes)).doesNotContain(LibraryArchiveLayout.COMPLETION_FILE_NAME)
    }

    @Test
    fun enforcesEntryHikePhotoManifestAndItemLimitsAtAndJustBeyondBounds() {
        val edited = largeEditedHike()
        val small = smallHike()
        val photoPayload = ByteArray(128) { it.toByte() }
        val manifestBytes = LibraryArchiveCodec.encodeManifest(manifest(hikeCount = 2)).size.toLong()
        val completionBytes = LibraryArchiveCodec.encodeCompletion(LibraryArchiveCompletion(2, 2)).size.toLong()
        val exactLimits = LibraryArchiveLimits(
            maxEntries = 6, // manifest + 2 hike.json + 2 photos + completion
            maxHikes = 2,
            maxPhotos = 2,
            maxManifestBytes = maxOf(manifestBytes, completionBytes),
            maxPhotoBytes = 128L,
            maxRoutePoints = 6,
            maxPlacesPerHike = 3,
            maxWalksPerHike = 2,
            maxPhotosPerHike = 2
        )

        val atLimits = writeArchive(listOf(edited, small), exactLimits) { photoPayload }
        assertThat(atLimits.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 2, photoCount = 2))
        val staged = readArchive(atLimits.bytes, exactLimits) as LibraryArchiveReadResult.Staged
        assertThat(staged.hikes).hasSize(2)
        for (hike in staged.hikes) {
            val decoded = hike.recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
            assertThat(LibraryArchiveSanitizer.sanitize(decoded, exactLimits)).isNotNull()
        }

        val failingLimits = listOf(
            exactLimits.copy(maxEntries = 5),
            exactLimits.copy(maxHikes = 1),
            exactLimits.copy(maxPhotos = 1),
            exactLimits.copy(maxManifestBytes = minOf(manifestBytes, completionBytes) - 1),
            exactLimits.copy(maxPhotoBytes = 127L),
            exactLimits.copy(maxRoutePoints = 5),
            exactLimits.copy(maxPlacesPerHike = 2),
            exactLimits.copy(maxWalksPerHike = 1),
            exactLimits.copy(maxPhotosPerHike = 1)
        )
        for (tooTight in failingLimits) {
            val failed = writeArchive(listOf(edited, small), tooTight) { photoPayload }
            assertThat(failed.result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.TOO_LARGE))
            assertThat(entryNames(failed.bytes)).doesNotContain(LibraryArchiveLayout.COMPLETION_FILE_NAME)
        }
    }

    @Test
    fun enforcesRoutePointLimitsOnAllThreeRouteVersionsAndPendingCommunityPhotos() {
        val base = smallHike()
        val extraPoints = List(4) { i -> ArchivedRoutePoint(47.0 + i * 0.01, 8.0 + i * 0.01) }
        val limits = LibraryArchiveLimits(maxRoutePoints = 3, maxPhotosPerHike = 2)

        val cases = listOf(
            base.copy(route = extraPoints),
            base.copy(originalRoute = extraPoints),
            base.copy(rawRoute = extraPoints),
            base.copy(
                pendingCommunityPhotos = List(3) { i ->
                    ArchivedPendingCommunityPhoto(
                        commonsId = "M$i",
                        pageId = i,
                        latitude = 47.0,
                        longitude = 8.0,
                        capturedAtEpochMillis = 0L,
                        thumbnailUrl = "https://example.org/$i.jpg",
                        creditJson = "{}"
                    )
                }
            )
        )
        for (oversized in cases) {
            val attempt = writeArchive(listOf(oversized), limits)
            assertThat(attempt.result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.TOO_LARGE))
        }
    }

    @Test
    fun rejectsUnsafeIdsInvalidPhotoPathsAndBadManifestsCleanly() {
        val unsafeHike = smallHike().copy(id = "../escape")
        val placeOnlyWithFile = smallHike().copy(
            photos = listOf(
                ArchivedPhoto(id = "p", capturedAtEpochMillis = 0L, isPlaceOnly = true, file = "photos/1.jpeg")
            )
        )
        val badPhotoPath = smallHike().copy(
            photos = listOf(ArchivedPhoto(id = "p", capturedAtEpochMillis = 0L, file = "other/1.jpeg"))
        )
        val duplicatePhotoPath = smallHike().copy(
            photos = listOf(
                ArchivedPhoto(id = "p1", capturedAtEpochMillis = 0L, file = "photos/1.jpeg"),
                ArchivedPhoto(id = "p2", capturedAtEpochMillis = 0L, file = "photos/./1.jpeg")
            )
        )
        for (bad in listOf(unsafeHike, placeOnlyWithFile, badPhotoPath, duplicatePhotoPath)) {
            val attempt = writeArchive(listOf(bad), LibraryArchiveLimits())
            assertThat(attempt.result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.WRITE_FAILED))
            assertThat(entryNames(attempt.bytes)).doesNotContain(LibraryArchiveLayout.COMPLETION_FILE_NAME)
        }

        val badManifestOut = ByteArrayOutputStream()
        val badManifestResult = LibraryArchiveWriter(badManifestOut).use { writer ->
            assertThat(writer.writeManifest(manifest(hikeCount = 0).copy(version = 99)))
                .isEqualTo(LibraryBackupFailure.WRITE_FAILED)
            writer.writeCompletion()
        }
        assertThat(badManifestResult).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.WRITE_FAILED))
        assertThat(badManifestOut.toByteArray()).isEmpty()
    }

    private class WrittenArchive(val bytes: ByteArray, val result: LibraryArchiveWriteResult)

    private fun writeArchive(
        hikes: List<ArchivedHike>,
        limits: LibraryArchiveLimits,
        photoBytes: (ArchivedPhoto) -> ByteArray = { byteArrayOf(1, 2, 3) }
    ): WrittenArchive {
        val out = ByteArrayOutputStream()
        val result = LibraryArchiveWriter(out, limits).use { writer ->
            writer.writeManifest(manifest(hikeCount = hikes.size))
            for (hike in hikes) {
                writer.writeHike(hike) { photo -> ByteArrayInputStream(photoBytes(photo)) }
            }
            writer.writeCompletion()
        }
        return WrittenArchive(out.toByteArray(), result)
    }

    private fun readArchive(bytes: ByteArray, limits: LibraryArchiveLimits): LibraryArchiveReadResult =
        LibraryArchiveReader.read(ByteArrayInputStream(bytes), tempFolder.newFolder(), limits)

    private fun entryNames(bytes: ByteArray): List<String> = entryUncompressedSizes(bytes).keys.toList()

    private fun entryUncompressedSizes(bytes: ByteArray): Map<String, Long> {
        if (bytes.isEmpty()) return emptyMap()
        val sizes = LinkedHashMap<String, Long>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                sizes[entry.name] = input.readAllBytes().size.toLong()
            }
        }
        return sizes
    }

    private fun manifest(hikeCount: Int) = LibraryArchiveManifest(
        createdAtEpochMillis = 1_780_000_000_000L,
        hikeCount = hikeCount
    )

    private fun largeEditedHike(): ArchivedHike = ArchivedHike(
        id = "edited-hike",
        title = "Alpine Ridge Edited",
        customName = "Ridge + Raw",
        distanceMeters = 14_200.0,
        durationSeconds = 18_400.0,
        dateEpochMillis = 1_780_000_000_000L,
        routeEdit = LibraryArchiveCodec.encodeRouteEdit(RouteEdit(trimStartMeters = 100.0, trimEndMeters = 14_000.0)),
        surfaceMetersByCategory = mapOf("trail" to 10_000.0, "rock" to 4_200.0),
        difficultyMetersByGrade = mapOf("T3" to 14_200.0),
        route = List(4) { i -> ArchivedRoutePoint(47.1 + i * 0.01, 8.1 + i * 0.01, 1_500.0 + i, 100L + i) },
        originalRoute = List(5) { i -> ArchivedRoutePoint(47.0 + i * 0.01, 8.0 + i * 0.01, 1_450.0 + i, 50L + i) },
        rawRoute = List(6) { i ->
            ArchivedRoutePoint(
                latitude = 47.0 + i * 0.01,
                longitude = 8.0 + i * 0.01,
                elevationMeters = 1_450.0 + i,
                timestampEpochMillis = 10L + i,
                boundary = if (i == 3) RouteBoundary.PAUSED else null
            )
        },
        places = List(3) { i -> ArchivedPlace(id = "place-$i", latitude = 47.1, longitude = 8.1, name = "Peak $i") },
        walks = List(2) { i ->
            ArchivedWalk(
                id = "walk-$i",
                startedAtEpochMillis = 1_000L + i,
                endedAtEpochMillis = 2_000L + i,
                distanceMeters = 7_000.0,
                durationSeconds = 9_000.0,
                coveredIntervals = listOf(0.0, 7_000.0)
            )
        },
        photos = listOf(
            ArchivedPhoto(id = "photo-1", capturedAtEpochMillis = 1_500L, placeId = "place-0", file = "photos/1.jpeg"),
            ArchivedPhoto(id = "photo-2", capturedAtEpochMillis = 1_600L, isPlaceOnly = true, placeId = "place-1")
        )
    )

    private fun smallHike(): ArchivedHike = ArchivedHike(
        id = "small-hike",
        title = "Evening Walk",
        distanceMeters = 1_200.0,
        dateEpochMillis = 1_780_100_000_000L,
        route = listOf(ArchivedRoutePoint(47.5, 8.5), ArchivedRoutePoint(47.51, 8.51)),
        places = listOf(ArchivedPlace(id = "small-place", latitude = 47.5, longitude = 8.5, name = "Bench")),
        walks = listOf(
            ArchivedWalk(
                id = "small-walk",
                startedAtEpochMillis = 500L,
                endedAtEpochMillis = 900L,
                distanceMeters = 1_200.0,
                durationSeconds = 400.0
            )
        ),
        photos = listOf(ArchivedPhoto(id = "small-photo", capturedAtEpochMillis = 700L, file = "photos/1.jpeg"))
    )
}
