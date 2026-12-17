package app.openhikes.core.common.backup

import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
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
        assertThat(baseline.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 2, photoEntryCount = 2))
        val entrySizes = entryUncompressedSizes(baseline.bytes)
        val largeRecordBytes = entrySizes.getValue("hikes/1/hike.json")
        val totalBytes = entrySizes.values.sum()

        val exactRecordLimits = LibraryArchiveLimits(maxHikeRecordBytes = largeRecordBytes)
        val atRecord = writeArchive(listOf(largeEdited, small), exactRecordLimits) { photoPayload }
        assertThat(atRecord.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 2, photoEntryCount = 2))
        val stagedAtRecord = readArchive(atRecord.bytes, exactRecordLimits) as LibraryArchiveReadResult.Staged
        assertThat(stagedAtRecord.hikes).hasSize(2)
        val decodedEdited = stagedAtRecord.hikes[0].recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
        assertThat(LibraryArchiveSanitizer.sanitize(decodedEdited, exactRecordLimits, EnglishHikeTitleWords))
            .isEqualTo(largeEdited)
        val decodedSmall = stagedAtRecord.hikes[1].recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
        assertThat(LibraryArchiveSanitizer.sanitize(decodedSmall, exactRecordLimits, EnglishHikeTitleWords))
            .isEqualTo(small)

        val overRecordLimits = LibraryArchiveLimits(maxHikeRecordBytes = largeRecordBytes - 1)
        for (order in listOf(listOf(largeEdited, small), listOf(small, largeEdited))) {
            val overRecord = writeArchive(order, overRecordLimits) { photoPayload }
            assertThat(overRecord.result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.TOO_LARGE))
            assertThat(entryNames(overRecord.bytes)).doesNotContain(LibraryArchiveLayout.COMPLETION_FILE_NAME)
        }

        val exactTotalLimits = LibraryArchiveLimits(maxTotalBytes = totalBytes)
        val atTotal = writeArchive(listOf(largeEdited, small), exactTotalLimits) { photoPayload }
        assertThat(atTotal.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 2, photoEntryCount = 2))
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
        assertThat(atLimits.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 2, photoEntryCount = 2))
        val staged = readArchive(atLimits.bytes, exactLimits) as LibraryArchiveReadResult.Staged
        assertThat(staged.hikes).hasSize(2)
        for (hike in staged.hikes) {
            val decoded = hike.recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
            assertThat(LibraryArchiveSanitizer.sanitize(decoded, exactLimits, EnglishHikeTitleWords)).isNotNull()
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
    fun rejectsUnsafeIdsAndBadManifestsCleanly() {
        val unsafe = writeArchive(listOf(smallHike().copy(id = "../escape")), LibraryArchiveLimits())
        assertThat(unsafe.result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.WRITE_FAILED))
        assertThat(entryNames(unsafe.bytes)).doesNotContain(LibraryArchiveLayout.COMPLETION_FILE_NAME)

        val badManifestOut = ByteArrayOutputStream()
        val badManifestResult = LibraryArchiveWriter(badManifestOut).use { writer ->
            assertThat(writer.writeManifest(manifest(hikeCount = 0).copy(version = 99)))
                .isEqualTo(LibraryBackupFailure.WRITE_FAILED)
            writer.writeCompletion()
        }
        assertThat(badManifestResult).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.WRITE_FAILED))
        assertThat(badManifestOut.toByteArray()).isEmpty()
    }

    @Test
    fun photoPathsTheRestoreWouldNotStageAreOmittedInsteadOfLeftDangling() {
        val photos = listOf(
            photo(id = "outside", file = "other/1.jpeg"),
            photo(id = "nested", file = "photos/deep/2.jpeg"),
            photo(id = "hidden", file = "photos/.3.jpeg"),
            photo(id = "escape", file = "../photos/4.jpeg"),
            photo(id = "first", file = "photos/5.jpeg"),
            photo(id = "duplicate", file = "photos/./5.jpeg")
        )
        val out = ByteArrayOutputStream()
        val written = LibraryArchiveWriter(out).use { writer ->
            writer.writeManifest(manifest(hikeCount = 1))
            val result = writer.writeHike(hike("alpha", photos)) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
            assertThat(writer.writeCompletion()).isInstanceOf(LibraryArchiveWriteResult.Completed::class.java)
            result
        }

        assertThat(written).isEqualTo(LibraryArchiveHikeWriteResult.Written(photoCount = 1, omittedPhotoCount = 5))
        assertThat(entriesOf(out.toByteArray()).keys.filter { it.contains("/photos/") })
            .containsExactly("hikes/1/photos/5.jpeg")
        val staged = readArchive(out.toByteArray(), LibraryArchiveLimits()) as LibraryArchiveReadResult.Staged
        val decoded = staged.hikes.single().recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
        assertThat(decoded.photos.filter { it.file != null }.map { it.id }).containsExactly("first")
    }

    @Test
    fun originalGrowingPastThePhotoBoundWhileReadFailsTheWholeBackupInsteadOfOmittingIt() {
        val limits = LibraryArchiveLimits(maxPhotoBytes = 4L)
        val atLimit = writeArchive(listOf(smallHike()), limits) { ByteArray(4) }
        assertThat(atLimit.result).isEqualTo(LibraryArchiveWriteResult.Completed(hikeCount = 1, photoEntryCount = 1))
        assertThat(readArchive(atLimit.bytes, limits)).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)

        val pastLimit = writeArchive(listOf(smallHike()), limits) { ByteArray(5) }
        assertThat(pastLimit.result).isEqualTo(LibraryArchiveWriteResult.Failure(LibraryBackupFailure.TOO_LARGE))
        assertThat(entryNames(pastLimit.bytes)).doesNotContain(LibraryArchiveLayout.COMPLETION_FILE_NAME)
    }

    @Test
    fun measuringAgreesWithWritingAtAndJustPastEveryByteAndCountBound() {
        val hikes = listOf(largeEditedHike(), smallHike())
        val photoPayload = ByteArray(128) { it.toByte() }
        val baseline = writeArchive(hikes, LibraryArchiveLimits()) { photoPayload }
        val sizes = entryUncompressedSizes(baseline.bytes)
        val exact = LibraryArchiveLimits(
            maxEntries = sizes.size,
            maxHikes = 2,
            maxPhotos = 2,
            maxManifestBytes = maxOf(sizes.getValue("library.json"), sizes.getValue("library-complete.json")),
            maxHikeRecordBytes = maxOf(sizes.getValue("hikes/1/hike.json"), sizes.getValue("hikes/2/hike.json")),
            maxPhotoBytes = photoPayload.size.toLong(),
            maxTotalBytes = sizes.values.sum(),
            maxRoutePoints = 6,
            maxPlacesPerHike = 3,
            maxWalksPerHike = 2,
            maxPhotosPerHike = 2
        )
        val cases = listOf(
            exact to null,
            exact.copy(maxEntries = exact.maxEntries - 1) to LibraryBackupFailure.TOO_LARGE,
            exact.copy(maxHikes = 1) to LibraryBackupFailure.TOO_LARGE,
            exact.copy(maxPhotos = 1) to LibraryBackupFailure.TOO_LARGE,
            exact.copy(maxManifestBytes = exact.maxManifestBytes - 1) to LibraryBackupFailure.TOO_LARGE,
            exact.copy(maxHikeRecordBytes = exact.maxHikeRecordBytes - 1) to LibraryBackupFailure.TOO_LARGE,
            exact.copy(maxPhotoBytes = exact.maxPhotoBytes - 1) to LibraryBackupFailure.TOO_LARGE,
            exact.copy(maxTotalBytes = exact.maxTotalBytes - 1) to LibraryBackupFailure.TOO_LARGE,
            exact.copy(maxRoutePoints = 5) to LibraryBackupFailure.TOO_LARGE
        )
        for ((limits, expected) in cases) {
            val written = writeArchive(hikes, limits) { photoPayload }.result
            val measured = LibraryArchiveWriter.measuring(limits).use { writer ->
                writer.writeManifest(manifest(hikeCount = hikes.size))
                for (hike in hikes) writer.measureHike(hike) { photoPayload.size.toLong() }
                writer.writeCompletion()
            }
            assertThat(measured).isEqualTo(written)
            assertThat((written as? LibraryArchiveWriteResult.Failure)?.reason).isEqualTo(expected)
        }
    }

    @Test
    fun nullPhotoStreamOmitsZipEntryAndClearsDanglingFileReferenceWhileKeepingMetadata() {
        val photo = ArchivedPhoto(
            id = "p1",
            capturedAtEpochMillis = 1_780_000_001_000L,
            latitude = 47.7185,
            longitude = 12.8318,
            placeId = "hut",
            isPlaceOnly = false,
            file = "photos/1.jpeg"
        )
        val out = ByteArrayOutputStream()
        val writeResult: LibraryArchiveHikeWriteResult
        LibraryArchiveWriter(out).use { writer ->
            writer.writeManifest(manifest(hikeCount = 1))
            writeResult = writer.writeHike(hike("alpha", photos = listOf(photo))) { null }
            writer.writeCompletion()
        }

        assertThat(writeResult).isEqualTo(LibraryArchiveHikeWriteResult.Written(photoCount = 0, omittedPhotoCount = 1))
        val entries = entriesOf(out.toByteArray())
        assertThat(entries.keys).containsExactly("library.json", "hikes/1/hike.json", "library-complete.json")
        val completion = LibraryArchiveCodec.decodeCompletion(entries.getValue("library-complete.json"))
        assertThat(completion).isEqualTo(LibraryArchiveCompletion(hikeCount = 1, photoCount = 0))

        val staged = LibraryArchiveReader.read(ByteArrayInputStream(out.toByteArray()), tempFolder.newFolder())
        assertThat(staged).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)
        val firstHike = (staged as LibraryArchiveReadResult.Staged).hikes.single()
        assertThat(firstHike.photoFiles).isEmpty()
        val decodedPhoto = firstHike.recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!.photos.single()
        assertThat(decodedPhoto.file).isNull()
        assertThat(decodedPhoto.isPlaceOnly).isFalse()
        assertThat(decodedPhoto.latitude).isEqualTo(47.7185)
        assertThat(decodedPhoto.longitude).isEqualTo(12.8318)
        assertThat(decodedPhoto.placeId).isEqualTo("hut")
        assertThat(decodedPhoto.capturedAtEpochMillis).isEqualTo(1_780_000_001_000L)
    }

    @Test
    fun unreadableStreamsOmitOnlyAffectedPhotosWithoutCountingMarkersOrAlreadyNullRecords() {
        val healthyBytes = byteArrayOf(1, 2, 3, 4)
        val photos = listOf(
            photo(id = "throws-open", file = "photos/1.jpeg"),
            photo(id = "throws-read", file = "photos/2.jpeg"),
            photo(id = "empty-stream", file = "photos/3.jpeg"),
            photo(id = "marker", isPlaceOnly = true, file = "photos/marker.jpeg"),
            photo(id = "already-omitted", isPlaceOnly = false, file = null),
            photo(id = "healthy", file = "photos/5.jpeg")
        )
        val out = ByteArrayOutputStream()
        val writeResult: LibraryArchiveHikeWriteResult
        LibraryArchiveWriter(out).use { writer ->
            writer.writeManifest(manifest(hikeCount = 1))
            writeResult = writer.writeHike(hike("alpha", photos = photos)) { item ->
                when (item.id) {
                    "throws-open" -> throw IOException("Removed before open")
                    "throws-read" -> object : InputStream() {
                        override fun read(): Int = throw IOException("Unreadable file")
                    }
                    "empty-stream" -> ByteArrayInputStream(ByteArray(0))
                    "healthy" -> ByteArrayInputStream(healthyBytes)
                    else -> error("Should not open ${item.id}")
                }
            }
            writer.writeCompletion()
        }

        assertThat(writeResult).isEqualTo(LibraryArchiveHikeWriteResult.Written(photoCount = 1, omittedPhotoCount = 3))
        val entries = entriesOf(out.toByteArray())
        assertThat(entries.keys).containsExactly(
            "library.json",
            "hikes/1/photos/5.jpeg",
            "hikes/1/hike.json",
            "library-complete.json"
        )
        val staged = LibraryArchiveReader.read(ByteArrayInputStream(out.toByteArray()), tempFolder.newFolder())
        assertThat(staged).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)
        val firstHike = (staged as LibraryArchiveReadResult.Staged).hikes.single()
        assertThat(firstHike.photoFileFor("photos/5.jpeg")?.readBytes()).isEqualTo(healthyBytes)
        val decoded = firstHike.recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
        assertThat(decoded.photos.associate { it.id to it.file }).containsExactly(
            "throws-open",
            null,
            "throws-read",
            null,
            "empty-stream",
            null,
            "marker",
            null,
            "already-omitted",
            null,
            "healthy",
            "photos/5.jpeg"
        )
    }

    @Test
    fun originalFailingMidReadIsOmittedOnceWithoutEndingTheBackupOrLeavingAReference() {
        val healthyBytes = byteArrayOf(9, 8, 7)
        val photos = listOf(
            photo(id = "half-read", file = "photos/1.jpeg"),
            photo(id = "healthy", file = "photos/2.jpeg")
        )
        val out = ByteArrayOutputStream()
        val writeResult: LibraryArchiveHikeWriteResult
        LibraryArchiveWriter(out).use { writer ->
            writer.writeManifest(manifest(hikeCount = 1))
            writeResult = writer.writeHike(hike("alpha", photos = photos)) { item ->
                when (item.id) {
                    "half-read" -> object : InputStream() {
                        private var served = 0

                        override fun read(): Int = if (served++ < 100_000) 0xFF else throw IOException("Card removed")
                    }
                    else -> ByteArrayInputStream(healthyBytes)
                }
            }
            writer.writeCompletion()
        }

        assertThat(writeResult).isEqualTo(LibraryArchiveHikeWriteResult.Written(photoCount = 1, omittedPhotoCount = 1))
        val entries = entriesOf(out.toByteArray())
        val photoEntries = entries.keys.filter { it.startsWith("hikes/1/photos/") }
        val completion = LibraryArchiveCodec.decodeCompletion(entries.getValue("library-complete.json"))
        assertThat(completion).isEqualTo(LibraryArchiveCompletion(hikeCount = 1, photoCount = photoEntries.size))
        val staged = LibraryArchiveReader.read(ByteArrayInputStream(out.toByteArray()), tempFolder.newFolder())
        assertThat(staged).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)
        val firstHike = (staged as LibraryArchiveReadResult.Staged).hikes.single()
        val decoded = firstHike.recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)!!
        assertThat(decoded.photos.associate { it.id to it.file })
            .containsExactly("half-read", null, "healthy", "photos/2.jpeg")
        assertThat(firstHike.photoFileFor("photos/2.jpeg")?.readBytes()).isEqualTo(healthyBytes)
    }

    @Test
    fun midStreamOutputFailureStillPropagatesInsteadOfBeingTreatedAsOmittedPhoto() {
        val failingOut = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (size() > 128) throw IOException("Disk full")
                super.write(b, off, len)
            }
        }
        var caught: IOException? = null
        try {
            LibraryArchiveWriter(failingOut).use { writer ->
                writer.writeManifest(manifest(hikeCount = 1))
                writer.writeHike(hike("alpha", photos = listOf(photo("p1", file = "photos/1.jpeg")))) {
                    ByteArrayInputStream(ByteArray(2_048))
                }
            }
        } catch (error: IOException) {
            caught = error
        }
        assertThat(caught).isNotNull()
        assertThat(LibraryArchiveReader.read(ByteArrayInputStream(failingOut.toByteArray()), tempFolder.newFolder()))
            .isEqualTo(LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE))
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

    private fun entriesOf(archive: ByteArray): Map<String, ByteArray> =
        ZipInputStream(ByteArrayInputStream(archive)).use { input ->
            buildMap {
                while (true) {
                    val entry = input.nextEntry ?: break
                    put(entry.name, input.readAllBytes())
                }
            }
        }

    private fun hike(id: String, photos: List<ArchivedPhoto>) = ArchivedHike(
        id = id,
        title = "Hike $id",
        distanceMeters = 1_000.0,
        dateEpochMillis = 1_780_000_000_000L,
        route = listOf(ArchivedRoutePoint(47.0, 8.0), ArchivedRoutePoint(47.001, 8.001)),
        photos = photos
    )

    private fun photo(id: String, isPlaceOnly: Boolean = false, file: String?) = ArchivedPhoto(
        id = id,
        capturedAtEpochMillis = 1_780_000_000_000L,
        isPlaceOnly = isPlaceOnly,
        file = file
    )
}
