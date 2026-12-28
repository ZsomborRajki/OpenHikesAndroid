package app.openhikes.core.common.photos

import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteCoordinate
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HikeArchiveReaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val gpx = "<gpx/>".encodeToByteArray()

    @Test
    fun readsBuilderArchiveAndResolvesWaypointLinksBesideTheGpx() {
        val archive = writeHikeArchive(
            hike = sampleHike(),
            readPhotoBytes = { photo -> if (photo.id == "anchored") jpeg else png }
        )
        val staging = temporaryFolder.newFolder("staging")

        val contents = readSuccess(archive.zipBytes, staging)

        assertThat(contents.gpxFileName).isEqualTo("Thumsee Loop-2026-07-10.gpx")
        assertThat(contents.gpxBytes.decodeToString()).contains("<link href=\"Photos/photo-1.jpeg\"/>")
        assertThat(contents.photoFiles.keys).containsExactly("Photos/photo-1.jpeg", "Photos/photo-2.png").inOrder()
        assertThat(contents.photoFiles.values.all { it.parentFile == staging }).isTrue()
        assertThat(contents.photoFileFor("Photos/photo-1.jpeg")?.readBytes()).isEqualTo(jpeg)
        assertThat(contents.photoFileFor(" ./Photos/photo-2.png ")?.readBytes()).isEqualTo(png)
        assertThat(contents.photoFileFor("../Photos/photo-1.jpeg")).isNull()
        assertThat(contents.photoFileFor("/Photos/photo-1.jpeg")).isNull()
        assertThat(contents.photoFileFor("file:Photos/photo-1.jpeg")).isNull()
        assertThat(contents.photoFileFor("Photos/photo-3.jpeg")).isNull()
    }

    @Test
    fun keepsOnlyTheCreditsFilesBesideTheGpx() {
        val zip = zipOf(
            "Hike/Credits.txt" to "beside".encodeToByteArray(),
            "Credits.txt" to "root".encodeToByteArray(),
            "Hike/Other/Credits.json" to "elsewhere".encodeToByteArray(),
            "Hike/Credits.json" to "data".encodeToByteArray(),
            "Hike/Hike.gpx" to gpx
        )

        val contents = readSuccess(zip, temporaryFolder.newFolder("staging"))

        assertThat(contents.creditsText?.decodeToString()).isEqualTo("beside")
        assertThat(contents.creditsData?.decodeToString()).isEqualTo("data")
    }

    @Test
    fun refusesAnArchiveWithMoreCreditsFilesThanAnyWriterLeavesOrAnOversizedOne() {
        val crowded = zipOf(
            *Array(9) { index -> "Folder$index/Credits.txt" to "x".encodeToByteArray() },
            "Hike.gpx" to gpx
        )
        val oversized = zipOf(
            "Credits.json" to ByteArray(HikeArchiveCredits.MAX_FILE_BYTES + 1),
            "Hike.gpx" to gpx
        )

        assertThat(readFailure(crowded, temporaryFolder.newFolder("crowded"))).isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(readFailure(oversized, temporaryFolder.newFolder("oversized"))).isEqualTo(GpxImportFailure.TOO_LARGE)
    }

    @Test
    fun refusesTwoCreditsEntriesAtOnePathRatherThanPickOne() {
        val twin = "Hike/Credits.jsoX"
        val zip = zipOf(
            "Hike/Credits.json" to "first".encodeToByteArray(),
            twin to "second".encodeToByteArray(),
            "Hike/Hike.gpx" to gpx
        ).let { bytes ->
            // ZipOutputStream refuses a repeated name, so the second entry is renamed in place.
            String(bytes, Charsets.ISO_8859_1).replace(twin, "Hike/Credits.json").toByteArray(Charsets.ISO_8859_1)
        }

        assertThat(readFailure(zip, temporaryFolder.newFolder("twin"))).isEqualTo(GpxImportFailure.UNREADABLE)
    }

    @Test
    fun readsARezippedArchiveAndSkipsResourceForksHiddenFilesAndStrayPhotos() {
        val zip = zipOf(
            "__MACOSX/Photos/._photo-1.jpeg" to jpeg,
            "Photos/photo-1.jpeg" to jpeg,
            "Photos/.DS_Store" to png,
            "Elsewhere/Photos/photo-9.jpeg" to jpeg,
            "Thumsee Loop.gpx" to gpx,
            "Credits.txt" to "credits".encodeToByteArray()
        )

        val contents = readSuccess(zip, temporaryFolder.newFolder("staging"))

        assertThat(contents.gpxFileName).isEqualTo("Thumsee Loop.gpx")
        assertThat(contents.photoFiles.keys).containsExactly("Photos/photo-1.jpeg")
    }

    @Test
    fun refusesZipsThatAreNotASingleHikeArchive() {
        val staging = temporaryFolder.newFolder("staging")
        val noGpx = zipOf("Hike/Photos/photo-1.jpeg" to jpeg)
        val twoGpx = zipOf("A/A.gpx" to gpx, "B/B.gpx" to gpx)
        val truncated = zipOf("Hike/Hike.gpx" to ByteArray(4_096) { it.toByte() }).copyOf(80)

        assertThat(readFailure(noGpx, staging)).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(readFailure(twoGpx, staging)).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(readFailure(truncated, staging)).isEqualTo(GpxImportFailure.UNREADABLE)
    }

    @Test
    fun requiresTheWholeDirectoryAndCommentEvenWhenAllLocalEntriesArrived() {
        val staging = temporaryFolder.newFolder("staging")
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.setComment("x".repeat(65_535))
            // A complete personal export in iOS folder order, with no credits.
            // An entry comment too, so the directory crosses the reader’s buffer.
            zip.putNextEntry(ZipEntry("Hike/Photos/photo-1.jpeg").apply { comment = "c".repeat(65_400) })
            zip.write(jpeg)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("Hike/Hike.gpx"))
            zip.write(gpx)
            zip.closeEntry()
        }
        val bytes = out.toByteArray()

        assertThat(readSuccess(bytes, staging).photoFiles.keys).containsExactly("Photos/photo-1.jpeg")
        for (missing in listOf(1, 65_535 + 1, 65_535 + ZipEntry.ENDHDR + 1)) {
            assertThat(readFailure(bytes.copyOf(bytes.size - missing), staging)).isEqualTo(GpxImportFailure.UNREADABLE)
        }
    }

    @Test
    fun refusesAnEndRecordThatDisagreesWithTheEntriesOrTheDirectoryPosition() {
        val staging = temporaryFolder.newFolder("staging")
        val complete = zipOf("Hike.gpx" to gpx, "Photos/a.png" to png)
        for (field in listOf(4, 6, ZipEntry.ENDSUB, ZipEntry.ENDTOT, ZipEntry.ENDOFF, ZipEntry.ENDSIZ)) {
            val changed = complete.copyOf()
            changed[changed.size - ZipEntry.ENDHDR + field]++

            assertThat(readFailure(changed, staging)).isEqualTo(GpxImportFailure.UNREADABLE)
        }
    }

    @Test
    fun refusesCreditsRenamedInOnlyOneHeaderEvenWhenThePayloadIsIntact() {
        val staging = temporaryFolder.newFolder("staging")
        val archive = zipOf("Hike.gpx" to gpx, "Photos/a.png" to png, "Credits.txt" to "credit".encodeToByteArray())
        val raw = String(archive, Charsets.ISO_8859_1)
        for (index in listOf(raw.indexOf("Credits.txt"), raw.lastIndexOf("Credits.txt"))) {
            val changed = archive.copyOf()
            changed[index] = 'X'.code.toByte()

            assertThat(readFailure(changed, staging)).isEqualTo(GpxImportFailure.UNREADABLE)
        }
    }

    @Test
    fun matchesEachLocalEntryOnceByOffsetRegardlessOfDirectoryOrder() {
        val staging = temporaryFolder.newFolder("staging")
        val first = "Hike.gpx"
        val archive = zipOf(first to gpx, "Photos/a.png" to png)
        val end = archive.size - ZipEntry.ENDHDR
        val directory = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN).getInt(end + ZipEntry.ENDOFF)
        val second = directory + ZipEntry.CENHDR + first.length
        val reversed = archive.copyOf()
        archive.copyInto(reversed, directory, second, end)
        archive.copyInto(reversed, directory + end - second, directory, second)

        assertThat(readSuccess(reversed, staging).photoFiles.keys).containsExactly("Photos/a.png")

        val fields = listOf(
            0,
            ZipEntry.CENOFF,
            ZipEntry.CENCRC,
            ZipEntry.CENSIZ,
            ZipEntry.CENLEN,
            ZipEntry.CENHOW,
            ZipEntry.CENFLG,
            ZipEntry.CENDSK
        )
        for (field in fields) {
            val changed = archive.copyOf()
            changed[second + field]++

            assertThat(readFailure(changed, staging)).isEqualTo(GpxImportFailure.UNREADABLE)
        }
        archive.copyInto(archive, second, directory, second)
        assertThat(readFailure(archive, staging)).isEqualTo(GpxImportFailure.UNREADABLE)
    }

    @Test
    fun acceptsStoredPhotoAndDeflatedGpxWithUnsignedDescriptorOnAShortReadingStream() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            val photo = ZipEntry("Photos/é.png").apply {
                method = ZipEntry.STORED
                size = png.size.toLong()
                crc = CRC32().apply { update(png) }.value
            }
            zip.putNextEntry(photo)
            zip.write(png)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("Hike.gpx"))
            zip.write(gpx)
            zip.closeEntry()
        }
        // Remove the optional four-byte signature from the final data descriptor.
        val archive = out.toByteArray()
        val end = archive.size - ZipEntry.ENDHDR
        val bytes = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN)
        val directory = bytes.getInt(end + ZipEntry.ENDOFF)
        bytes.putInt(end + ZipEntry.ENDOFF, directory - 4)
        val signature = directory - ZipEntry.EXTHDR
        val unsigned = archive.copyOf(signature) + archive.copyOfRange(signature + 4, archive.size)
        val stream = object : ByteArrayInputStream(unsigned) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int =
                super.read(target, offset, minOf(length, 3))
        }

        val result = HikeArchiveReader.read(stream, temporaryFolder.newFolder("staging"))

        assertThat((result as GpxParseResult.Success).value.photoFiles.keys).containsExactly("Photos/é.png")
    }

    @Test
    fun stopsAtTheFirstInvalidDirectoryHeader() {
        val archive = zipOf("Hike.gpx" to gpx)
        val end = archive.size - ZipEntry.ENDHDR
        val directory = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN).getInt(end + ZipEntry.ENDOFF)
        val stream = ByteArrayInputStream(archive.copyOf(directory) + ByteArray(1_000_000))

        val result = HikeArchiveReader.read(stream, temporaryFolder.newFolder("staging"))

        assertThat(result).isEqualTo(GpxParseResult.Failure(GpxImportFailure.UNREADABLE))
        assertThat(stream.available()).isGreaterThan(990_000)
    }

    @Test
    fun stopsReadingWhenTheRemainingBytesCannotBeASingleEntryDirectory() {
        val zip = ByteArrayInputStream(zipOf("Hike.gpx" to gpx) + ByteArray(1_000_000))

        val result = HikeArchiveReader.read(zip, temporaryFolder.newFolder("staging"))

        assertThat(result).isEqualTo(GpxParseResult.Failure(GpxImportFailure.UNREADABLE))
        assertThat(zip.available()).isGreaterThan(0)
    }

    @Test
    fun stopsAtEachBoundOnWhatIsActuallyDecompressed() {
        val staging = temporaryFolder.newFolder("staging")
        val twoPhotos = zipOf("Hike/Hike.gpx" to gpx, "Hike/Photos/a.jpeg" to jpeg, "Hike/Photos/b.jpeg" to jpeg)

        assertThat(readSuccess(twoPhotos, staging, HikeArchiveLimits()).photoFiles).hasSize(2)
        assertThat(readFailure(twoPhotos, staging, HikeArchiveLimits(maxEntries = 2)))
            .isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(readFailure(twoPhotos, staging, HikeArchiveLimits(maxGpxBytes = gpx.size - 1)))
            .isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(readFailure(twoPhotos, staging, HikeArchiveLimits(maxPhotos = 1)))
            .isEqualTo(GpxImportFailure.TOO_LARGE)
        val total = gpx.size + 2L * jpeg.size
        assertThat(readFailure(twoPhotos, staging, HikeArchiveLimits(maxTotalBytes = total - 1)))
            .isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(readSuccess(twoPhotos, staging, HikeArchiveLimits(maxTotalBytes = total)).photoFiles).hasSize(2)

        val skippedBomb = zipOf("Hike/Hike.gpx" to gpx, "Hike/Credits.txt" to ByteArray(1_000_000))
        assertThat(readFailure(skippedBomb, staging, HikeArchiveLimits(maxTotalBytes = 100_000)))
            .isEqualTo(GpxImportFailure.TOO_LARGE)
    }

    @Test
    fun aPhotoPastItsOwnLimitIsLeftOutAndNamedAndEverythingAroundItIsRead() {
        val staging = temporaryFolder.newFolder("staging")
        // iOS zips a folder in no promised order, so the photo can come before the .gpx and the credits.
        val zip = zipOf(
            "Hike/Photos/photo-1.dng" to png + 0,
            "Hike/Photos/photo-2.png" to png,
            "Hike/Hike.gpx" to gpx,
            "Elsewhere/Photos/photo-9.dng" to png + 0,
            "Hike/Photos/photo-3.jpeg" to jpeg,
            "Hike/Credits.txt" to "credits".encodeToByteArray()
        )

        val contents = readSuccess(zip, staging, HikeArchiveLimits(maxPhotoBytes = png.size.toLong()))

        assertThat(contents.tooLargePhotos).containsExactly("Photos/photo-1.dng")
        assertThat(contents.photoFiles.mapValues { (_, file) -> file.readBytes().toList() }).containsExactly(
            "Photos/photo-2.png",
            png.toList(),
            "Photos/photo-3.jpeg",
            jpeg.toList()
        )
        assertThat(contents.photoFileFor("Photos/photo-1.dng")).isNull()
        assertThat(contents.creditsText?.decodeToString()).isEqualTo("credits")
        assertThat(staging.listFiles()).hasLength(2)
    }

    @Test
    fun whatWasWrittenOfATooLargePhotoIsGoneWhileTheRestOfItIsReadPast() {
        val staging = temporaryFolder.newFolder("staging")
        // Random, so the zip is as long as what it unpacks to and its place tells the photo's.
        val large = Random(0).nextBytes(400_000)
        val onDisk = ArrayList<Pair<Int, Long>>()
        val zip = object : ByteArrayInputStream(zipOf("Photos/a.dng" to large, "Hike.gpx" to gpx)) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                onDisk += pos to staging.listFiles().orEmpty().sumOf { it.length() }
                return super.read(target, offset, length)
            }
        }

        val result = HikeArchiveReader.read(zip, staging, HikeArchiveLimits(maxPhotoBytes = 100_000))

        assertThat((result as GpxParseResult.Success).value.tooLargePhotos).containsExactly("Photos/a.dng")
        assertThat(onDisk.maxOf { (_, bytes) -> bytes }).isIn(Range.closed(80_000L, 100_000L))
        val readPast = onDisk.filter { (position, _) -> position > 120_000 }.map { (_, bytes) -> bytes }
        assertThat(readPast.size).isGreaterThan(100)
        assertThat(readPast.toSet()).containsExactly(0L)
    }

    @Test
    fun ofTwoPhotosAtOnePathTheFirstThatFitsIsKeptAndHarmsNoOther() {
        val staging = temporaryFolder.newFolder("staging")
        val zip = zipOf(
            "Photos/a.png" to png,
            "./Photos/a.png" to jpeg,
            "Photos/b.dng" to png + 0,
            "./Photos/b.dng" to jpeg,
            "Photos/c.png" to png,
            "Photos/d.dng" to png + 0,
            "Hike.gpx" to gpx
        )

        val contents = readSuccess(zip, staging, HikeArchiveLimits(maxPhotoBytes = png.size.toLong()))

        assertThat(contents.photoFiles.mapValues { (_, file) -> file.readBytes().toList() }).containsExactly(
            "Photos/a.png",
            png.toList(),
            "Photos/b.dng",
            jpeg.toList(),
            "Photos/c.png",
            png.toList()
        )
        assertThat(contents.tooLargePhotos).containsExactly("Photos/b.dng", "Photos/d.dng").inOrder()
    }

    @Test
    fun aPhotoThatCannotBeStagedIsNotTheArchivesFault() {
        val zip = zipOf("Hike.gpx" to gpx, "Photos/a.png" to png)

        assertThat(readFailure(zip, File(temporaryFolder.root, "no-such-folder"))).isEqualTo(GpxImportFailure.NOT_SAVED)
    }

    @Test
    fun anArchiveCutOffInsideATooLargePhotoIsRefused() {
        val staging = temporaryFolder.newFolder("staging")
        val zip = zipOf("Hike.gpx" to gpx, "Photos/a.dng" to Random(0).nextBytes(100_000)).copyOf(50_000)

        assertThat(readFailure(zip, staging, HikeArchiveLimits(maxPhotoBytes = 10_000)))
            .isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(staging.listFiles()).isEmpty()
    }

    @Test
    fun photosLeftOutForTheirSizeStillCountTowardsTheArchivesOwnBounds() {
        val staging = temporaryFolder.newFolder("staging")
        val zip = zipOf("Photos/a.png" to png, "Photos/b.png" to png, "Photos/c.png" to png, "Hike.gpx" to gpx)
        val total = 3L * png.size + gpx.size
        val bounds = HikeArchiveLimits(maxEntries = 4, maxPhotos = 3, maxPhotoBytes = 1, maxTotalBytes = total)

        assertThat(readSuccess(zip, staging, bounds).tooLargePhotos).hasSize(3)
        val oneLess = listOf(
            bounds.copy(maxEntries = 3),
            bounds.copy(maxPhotos = 2),
            bounds.copy(maxTotalBytes = total - 1),
            // The last large photo is what passes the total here, on its very last byte.
            bounds.copy(maxTotalBytes = 3L * png.size - 1)
        )
        for (limits in oneLess) {
            assertWithMessage("$limits").that(readFailure(zip, staging, limits)).isEqualTo(GpxImportFailure.TOO_LARGE)
        }
        assertThat(staging.listFiles()).isEmpty()
    }

    @Test
    fun aPhotoThatUnpacksWithoutEndStopsAtTheTotalAndIsNotReadThrough() {
        val staging = temporaryFolder.newFolder("staging")
        // Random, so the zip is as long as what it unpacks to and shows how far it was read.
        val endless = Random(0).nextBytes(1_000_000)
        val bytes = zipOf("Photos/a.jpeg" to endless, "Hike.gpx" to gpx)
        val zip = ByteArrayInputStream(bytes)
        val limits = HikeArchiveLimits(maxPhotoBytes = 1_000, maxTotalBytes = 100_000)

        val result = HikeArchiveReader.read(zip, staging, limits)

        assertThat(result).isEqualTo(GpxParseResult.Failure(GpxImportFailure.TOO_LARGE))
        // Past the photo's own limit, up to the archive's, and no further than a buffer beyond it.
        assertThat(bytes.size - zip.available()).isIn(Range.closed(100_000, 110_000))
        assertThat(staging.listFiles()).isEmpty()
    }

    @Test
    fun neverStagesAnEntryUnderItsOwnNameSoTraversalCannotEscape() {
        val outside = temporaryFolder.newFolder("outside")
        val staging = File(outside, "staging").apply { mkdirs() }
        val zip = zipOf(
            "Hike/Hike.gpx" to gpx,
            "Hike/Photos/../../escape.jpeg" to jpeg,
            "../Photos/escape.jpeg" to jpeg,
            "/Photos/escape.jpeg" to jpeg
        )

        val contents = readSuccess(zip, staging)

        assertThat(contents.photoFiles).isEmpty()
        assertThat(outside.walkTopDown().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun recognizesAZipByItsHeaderAlone() {
        assertThat(HikeArchiveReader.startsLikeZip(ByteArrayInputStream(zipOf("Hike/Hike.gpx" to gpx)))).isTrue()
        assertThat(HikeArchiveReader.startsLikeZip(ByteArrayInputStream("<?xml version=\"1.0\"?>".toByteArray())))
            .isFalse()
        assertThat(HikeArchiveReader.startsLikeZip(ByteArrayInputStream(byteArrayOf(0x50, 0x4B)))).isFalse()
    }

    private fun readSuccess(
        zip: ByteArray,
        staging: File,
        limits: HikeArchiveLimits = HikeArchiveLimits()
    ): HikeArchiveContents {
        val result = HikeArchiveReader.read(ByteArrayInputStream(zip), staging, limits)
        assertThat(result).isInstanceOf(GpxParseResult.Success::class.java)
        return (result as GpxParseResult.Success).value
    }

    private fun readFailure(
        zip: ByteArray,
        staging: File,
        limits: HikeArchiveLimits = HikeArchiveLimits()
    ): GpxImportFailure {
        val result = HikeArchiveReader.read(ByteArrayInputStream(zip), staging, limits)
        assertThat(result).isInstanceOf(GpxParseResult.Failure::class.java)
        return (result as GpxParseResult.Failure).reason
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun sampleHike(): Hike {
        val hikeId = HikeId("hike-archive")
        val start = Instant.parse("2026-07-10T08:00:00Z").toEpochMilli()
        return Hike(
            id = hikeId,
            title = "Thumsee Loop",
            distanceMeters = 500.0,
            dateEpochMillis = start,
            route = listOf(
                RouteCoordinate(47.7180, 12.8310, timestampEpochMillis = start),
                RouteCoordinate(47.7195, 12.8330, timestampEpochMillis = start + 300_000L)
            ),
            photos = listOf(
                HikePhoto(
                    id = "anchored",
                    hikeId = hikeId,
                    capturedAtEpochMillis = start + 60_000L,
                    coordinate = GeoCoordinate(47.7185, 12.8318)
                ),
                HikePhoto(
                    id = "unanchored",
                    hikeId = hikeId,
                    capturedAtEpochMillis = start + 120_000L,
                    pathExtension = "png"
                )
            )
        )
    }
}
