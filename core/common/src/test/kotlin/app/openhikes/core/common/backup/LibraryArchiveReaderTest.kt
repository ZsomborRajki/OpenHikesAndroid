package app.openhikes.core.common.backup

import app.openhikes.core.model.LibraryBackupFailure
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryArchiveReaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writerOutputStagesEveryRecordAndPhotoUnderGeneratedNames() {
        val photoBytes = byteArrayOf(1, 2, 3, 4)
        val archive = writeArchive(
            hikes = listOf(
                hike("alpha", photos = listOf(photo("p1", file = "photos/1.jpeg"), photo("p2", file = null))),
                hike("beta")
            ),
            photoBytes = { photoBytes }
        )
        val staging = tempFolder.newFolder("staging")

        val result = LibraryArchiveReader.read(ByteArrayInputStream(archive), staging)

        assertThat(result).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)
        val staged = result as LibraryArchiveReadResult.Staged
        assertThat(staged.manifest.hikeCount).isEqualTo(2)
        assertThat(staged.hikes).hasSize(2)
        val first = staged.hikes.first()
        val record = first.recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)
        assertThat(record?.id).isEqualTo("alpha")
        assertThat(first.photoFileFor("photos/1.jpeg")?.readBytes()).isEqualTo(photoBytes)
        assertThat(first.photoFileFor(null)).isNull()
        assertThat(staged.hikes[1].photoFiles).isEmpty()
        assertThat(staging.listFiles()!!.map { it.name }).containsExactly("hike-1.json", "hike-2.json", "photo-1")
    }

    @Test
    fun backupZippedAgainInsideAFolderStillReadsAndIgnoresStrayHikeFolders() {
        val original = writeArchive(hikes = listOf(hike("alpha")))
        val rezipped = ByteArrayOutputStream()
        ZipOutputStream(rezipped).use { zip ->
            ZipInputStream(ByteArrayInputStream(original)).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    zip.putNextEntry(ZipEntry("OpenHikes Library/${entry.name}"))
                    zip.write(input.readAllBytes())
                    zip.closeEntry()
                }
            }
            zip.putNextEntry(ZipEntry("__MACOSX/OpenHikes Library/._library.json"))
            zip.write(byteArrayOf(0))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("Elsewhere/hikes/9/hike.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }

        val result = LibraryArchiveReader.read(ByteArrayInputStream(rezipped.toByteArray()), tempFolder.newFolder())

        val staged = result as LibraryArchiveReadResult.Staged
        assertThat(staged.hikes).hasSize(1)
        assertThat(staged.hikes.single().recordFile!!.inputStream().use(LibraryArchiveCodec::decodeHike)?.id)
            .isEqualTo("alpha")
    }

    @Test
    fun refusesFilesThatAreNotLibraryBackups() {
        val notZip = "<gpx></gpx>".toByteArray()
        val singleHikeArchive = zipOf("Morning/Morning.gpx" to "<gpx/>".toByteArray())
        val wrongFormat = zipOf(
            "library.json" to """{"format":"other","version":1,"createdAtEpochMillis":0,"hikeCount":0}""".toByteArray()
        )
        val twoManifests = zipOf(
            "library.json" to LibraryArchiveCodec.encodeManifest(manifest()),
            "copy/library.json" to LibraryArchiveCodec.encodeManifest(manifest())
        )

        for (bytes in listOf(notZip, singleHikeArchive, wrongFormat, twoManifests)) {
            val result = LibraryArchiveReader.read(ByteArrayInputStream(bytes), tempFolder.newFolder())
            assertThat(result).isEqualTo(LibraryArchiveReadResult.Failure(LibraryBackupFailure.NOT_A_BACKUP))
        }
    }

    @Test
    fun stopsAtANewerFormatVersionBeforeStagingAnything() {
        val staging = tempFolder.newFolder()
        val archive = zipOf(
            "library.json" to LibraryArchiveCodec.encodeManifest(manifest().copy(version = 2)),
            "hikes/1/hike.json" to "{}".toByteArray()
        )

        val result = LibraryArchiveReader.read(ByteArrayInputStream(archive), staging)

        assertThat(result).isEqualTo(LibraryArchiveReadResult.Failure(LibraryBackupFailure.NEWER_VERSION))
        assertThat(staging.listFiles()).isEmpty()
    }

    @Test
    fun enforcesEntryHikePhotoAndByteLimitsOnWhatIsActuallyDecompressed() {
        val archive = writeArchive(
            hikes = listOf(
                hike(
                    "alpha",
                    photos = listOf(photo("p1", file = "photos/1.jpeg"), photo("p2", file = "photos/2.jpeg"))
                ),
                hike("beta")
            ),
            photoBytes = { ByteArray(4_096) }
        )
        val tooLarge = LibraryArchiveReadResult.Failure(LibraryBackupFailure.TOO_LARGE)

        fun readWith(limits: LibraryArchiveLimits) =
            LibraryArchiveReader.read(ByteArrayInputStream(archive), tempFolder.newFolder(), limits)

        assertThat(readWith(LibraryArchiveLimits(maxEntries = 3))).isEqualTo(tooLarge)
        assertThat(readWith(LibraryArchiveLimits(maxHikes = 1))).isEqualTo(tooLarge)
        assertThat(readWith(LibraryArchiveLimits(maxPhotos = 1))).isEqualTo(tooLarge)
        assertThat(readWith(LibraryArchiveLimits(maxPhotoBytes = 4_095))).isEqualTo(tooLarge)
        assertThat(readWith(LibraryArchiveLimits(maxHikeRecordBytes = 10))).isEqualTo(tooLarge)
        assertThat(readWith(LibraryArchiveLimits(maxManifestBytes = 10))).isEqualTo(tooLarge)
        assertThat(readWith(LibraryArchiveLimits(maxTotalBytes = 10))).isEqualTo(tooLarge)
        assertThat(readWith(LibraryArchiveLimits(maxTotalBytes = 8_000))).isEqualTo(tooLarge)
        assertThat(readWith(LibraryArchiveLimits())).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)
    }

    @Test
    fun distinguishesAFullPhoneFromFixedArchiveLimitsIncludingAtTheExactBoundary() {
        val bytes = writeArchive(listOf(hike("alpha", photos = listOf(photo("one", file = "photos/1.jpeg")))))
        val entries = entriesOf(bytes)
        val archive = zipOf("__MACOSX/._library.json" to ByteArray(4096), *entries.toTypedArray())
        val staged = entries.filter { it.first.startsWith("hikes/") }.sumOf { it.second.size.toLong() }
        val size = entriesOf(archive).sumOf { it.second.size.toLong() }
        val compatible = LibraryArchiveLimits(maxTotalBytes = size)
        val full = LibraryArchiveReadResult.Failure(LibraryBackupFailure.INSUFFICIENT_SPACE)
        val oversized = LibraryArchiveReadResult.Failure(LibraryBackupFailure.TOO_LARGE)

        fun read(budget: Long, limits: LibraryArchiveLimits = compatible) =
            LibraryArchiveReader.read(archive.inputStream(), tempFolder.newFolder(), limits, budget)

        assertThat(read(0)).isEqualTo(full)
        assertThat(read(staged - 1)).isEqualTo(full)
        assertThat(read(staged)).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)
        assertThat(read(staged, compatible.copy(maxTotalBytes = size - 1))).isEqualTo(oversized)
        assertThat(read(staged, compatible.copy(maxEntries = 1))).isEqualTo(oversized)
        assertThat(read(staged, compatible.copy(maxManifestBytes = 1))).isEqualTo(oversized)
    }

    @Test
    fun aLaterChunkOfTheSameEntryCanExceedAFixedLimitAfterSpaceRunsOut() {
        val payload = ByteArray(128 * 1024)
        val oversized = LibraryArchiveReadResult.Failure(LibraryBackupFailure.TOO_LARGE)
        val full = LibraryArchiveReadResult.Failure(LibraryBackupFailure.INSUFFICIENT_SPACE)

        fun read(path: String, limits: LibraryArchiveLimits = LibraryArchiveLimits()): LibraryArchiveReadResult {
            val staging = tempFolder.newFolder()
            val zip = zipOf(path to payload, "next/library.json" to payload)
            val result = LibraryArchiveReader.read(zip.inputStream(), staging, limits, stagingBudgetBytes = 1024)
            assertThat(staging.listFiles()).isEmpty()
            return result
        }

        assertThat(read("library.json")).isEqualTo(oversized)
        assertThat(read("library-complete.json")).isEqualTo(oversized)
        assertThat(read("hikes/1/hike.json", LibraryArchiveLimits(maxHikeRecordBytes = 96_000))).isEqualTo(oversized)
        assertThat(read("hikes/1/photos/1.jpeg", LibraryArchiveLimits(maxTotalBytes = 96_000))).isEqualTo(oversized)
        // The next entry would exceed the manifest limit, but the reader stops at the full phone.
        assertThat(read("hikes/1/hike.json")).isEqualTo(full)
        assertThat(read("notes/readme.txt")).isEqualTo(oversized)
    }

    @Test
    fun countsBytesOfSkippedEntriesSoABombHiddenInAnUnusedFileStillStops() {
        val bomb = ByteArray(1_000_000)
        val archive = zipOf(
            "library.json" to LibraryArchiveCodec.encodeManifest(manifest()),
            "notes/readme.txt" to bomb
        )

        val result = LibraryArchiveReader.read(
            ByteArrayInputStream(archive),
            tempFolder.newFolder(),
            LibraryArchiveLimits(maxTotalBytes = 500_000)
        )

        assertThat(result).isEqualTo(LibraryArchiveReadResult.Failure(LibraryBackupFailure.TOO_LARGE))
    }

    @Test
    fun neverWritesOutsideStagingAndRejectsPathsLeavingTheArchive() {
        val parent = tempFolder.newFolder("parent")
        val staging = File(parent, "staging").apply { mkdirs() }
        val archive = zipOf(
            "library.json" to LibraryArchiveCodec.encodeManifest(manifest()),
            "../hikes/1/hike.json" to "{}".toByteArray(),
            "/abs/hikes/1/photos/evil.jpeg" to byteArrayOf(1),
            "hikes/1/photos/../../../escape.jpeg" to byteArrayOf(1),
            "library-complete.json" to LibraryArchiveCodec.encodeCompletion(LibraryArchiveCompletion(0, 0))
        )

        val result = LibraryArchiveReader.read(ByteArrayInputStream(archive), staging)

        assertThat((result as LibraryArchiveReadResult.Staged).hikes).isEmpty()
        assertThat(parent.listFiles()!!.map { it.name }).containsExactly("staging")
        assertThat(staging.listFiles()).isEmpty()
    }

    @Test
    fun aBackupCutShortBetweenEntriesIsRefusedRatherThanRestoredInPart() {
        val whole = writeArchive(
            hikes = listOf(hike("alpha", photos = listOf(photo("p1", file = "photos/1.jpeg"))), hike("beta"))
        )
        val entries = entriesOf(whole)
        // Every entry up to the last hike arrived, and the zip still ends cleanly.
        val lostItsEnd = zipOf(*entries.dropLast(2).toTypedArray())
        val lostAHike = zipOf(*(entries.dropLast(2) + entries.last()).toTypedArray())
        val lostAPhoto = zipOf(*entries.filterNot { it.first.endsWith(".jpeg") }.toTypedArray())
        val unreadable = LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)

        for (bytes in listOf(lostItsEnd, lostAHike, lostAPhoto)) {
            assertThat(LibraryArchiveReader.read(ByteArrayInputStream(bytes), tempFolder.newFolder()))
                .isEqualTo(unreadable)
        }
        assertThat(
            LibraryArchiveReader.read(ByteArrayInputStream(zipOf(*entries.toTypedArray())), tempFolder.newFolder())
        )
            .isInstanceOf(LibraryArchiveReadResult.Staged::class.java)
    }

    private fun entriesOf(archive: ByteArray): List<Pair<String, ByteArray>> =
        ZipInputStream(ByteArrayInputStream(archive)).use { input ->
            generateSequence { input.nextEntry }.map { it.name to input.readAllBytes() }.toList()
        }

    private fun writeArchive(
        hikes: List<ArchivedHike>,
        photoBytes: (ArchivedPhoto) -> ByteArray = {
            byteArrayOf(0)
        }
    ): ByteArray {
        val out = ByteArrayOutputStream()
        LibraryArchiveWriter(out).use { writer ->
            writer.writeManifest(manifest().copy(hikeCount = hikes.size))
            for (hike in hikes) {
                writer.writeHike(hike) { photo -> ByteArrayInputStream(photoBytes(photo)) }
            }
            writer.writeCompletion()
        }
        return out.toByteArray()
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

    private fun manifest() = LibraryArchiveManifest(createdAtEpochMillis = 1_780_000_000_000L, hikeCount = 0)

    private fun hike(id: String, photos: List<ArchivedPhoto> = emptyList()) = ArchivedHike(
        id = id,
        title = "Hike $id",
        distanceMeters = 1_000.0,
        dateEpochMillis = 1_780_000_000_000L,
        route = listOf(ArchivedRoutePoint(47.0, 8.0), ArchivedRoutePoint(47.001, 8.001)),
        photos = photos
    )

    private fun photo(id: String, file: String?) = ArchivedPhoto(
        id = id,
        capturedAtEpochMillis = 1_780_000_000_000L,
        file = file
    )
}
