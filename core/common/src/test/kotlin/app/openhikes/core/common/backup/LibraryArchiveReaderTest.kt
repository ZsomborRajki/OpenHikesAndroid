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
        assertThat(LibraryArchiveReader.relativePath("photos/./1.jpeg")).isEqualTo("photos/1.jpeg")
        assertThat(LibraryArchiveReader.relativePath("photos/../../x")).isNull()
        assertThat(LibraryArchiveReader.relativePath("file:///etc/passwd")).isNull()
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

    @Test
    fun theLeadingManifestIsThatOfTheBackupAFileBeginsWithHoweverItEnds() {
        val whole = writeArchive(hikes = listOf(hike("alpha", photos = listOf(photo("p1", file = "photos/1.jpeg")))))
        fun manifestOf(bytes: ByteArray) = LibraryArchiveReader.readLeadingManifest(ByteArrayInputStream(bytes))
        val zippedAgain = zipOf(*entriesOf(whole).map { (name, bytes) -> "My Backup/$name" to bytes }.toTypedArray())

        assertThat(manifestOf(whole)).isEqualTo(manifest().copy(hikeCount = 1))
        assertThat(manifestOf(whole.copyOf(whole.size / 2))).isEqualTo(manifest().copy(hikeCount = 1))
        for (other in listOf(whole.copyOf(60), zippedAgain, ByteArray(0), "not a zip".toByteArray())) {
            assertThat(manifestOf(other)).isNull()
        }
    }

    /** A picked file can be any size, and hold far more than it seems to. */
    @Test
    fun lookingForTheLeadingManifestReadsNoFurther() {
        val zeros = ByteArray(32 * 1024 * 1024)
        val bomb = zipOf("photo.jpeg" to zeros, LibraryArchiveLayout.MANIFEST_FILE_NAME to ByteArray(10))
        val large = writeArchive(hikes = emptyList()) + zeros
        for (archive in listOf(bomb, large)) {
            val input = ByteArrayInputStream(archive)
            LibraryArchiveReader.readLeadingManifest(input)
            assertThat(archive.size - input.available()).isLessThan(4 * 1024)
        }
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
