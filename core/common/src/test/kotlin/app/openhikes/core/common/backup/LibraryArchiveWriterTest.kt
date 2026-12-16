package app.openhikes.core.common.backup

import app.openhikes.core.model.LibraryBackupFailure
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
        val writeResult: WrittenArchiveHike
        LibraryArchiveWriter(out).use { writer ->
            writer.writeManifest(manifest(hikeCount = 1))
            writeResult = writer.writeHike(hike("alpha", photos = listOf(photo))) { null }
            writer.writeCompletion()
        }

        assertThat(writeResult).isEqualTo(WrittenArchiveHike(photoCount = 0, omittedPhotoCount = 1))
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
        val writeResult: WrittenArchiveHike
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

        assertThat(writeResult).isEqualTo(WrittenArchiveHike(photoCount = 1, omittedPhotoCount = 3))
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
        val writeResult: WrittenArchiveHike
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

        assertThat(writeResult).isEqualTo(WrittenArchiveHike(photoCount = 1, omittedPhotoCount = 1))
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

    private fun entriesOf(archive: ByteArray): Map<String, ByteArray> =
        ZipInputStream(ByteArrayInputStream(archive)).use { input ->
            buildMap {
                while (true) {
                    val entry = input.nextEntry ?: break
                    put(entry.name, input.readAllBytes())
                }
            }
        }

    private fun manifest(hikeCount: Int) = LibraryArchiveManifest(
        createdAtEpochMillis = 1_780_000_000_000L,
        hikeCount = hikeCount
    )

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
