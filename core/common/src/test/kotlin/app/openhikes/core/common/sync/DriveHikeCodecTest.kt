package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPhoto
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertThrows
import org.junit.Test

class DriveHikeCodecTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val hike = ArchivedHike(
        id = "trail",
        title = "Ridge walk",
        distanceMeters = 500.0,
        dateEpochMillis = 25L,
        route = listOf(ArchivedRoutePoint(43.2, 17.3), ArchivedRoutePoint(47.0, 16.8, boundary = RouteBoundary.PAUSED)),
        walks = listOf(ArchivedWalk("outing", 11L, 14L, 42.0, 3.0))
    )
    private val live = DriveHike.changed(hike.id, hike, null, "phone")

    @Test
    fun onlyPortableHikeDataAndWalksGoOnTheWire() {
        val bytes = codec.encode(live)
        assertThat(codec.decode(hike.id, bytes)).isEqualTo(live)
        val json = unzip(bytes)
        assertThat(json).doesNotContain("photo")
        assertThat(json).doesNotContain("Photo")
        assertThat(json).doesNotContain("account")
        assertThat(json).contains("PAUSED")
        assertThat(json).contains("outing")
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(live.copy(hike = hike.copy(photos = listOf(ArchivedPhoto("never", 0L)))))
        }
    }

    @Test
    fun placeMarksMustDescribeTheSavedPlacesAndBelongToAnObservedWriter() {
        val saved = hike.copy(places = listOf(ArchivedPlace("spring", 43.2, 17.3)))
        val record = DriveHike.changed(hike.id, saved, live.version, "phone")
        assertThat(codec.decode(hike.id, codec.encode(record))).isEqualTo(record)
        val invalid = record.version.places.mapValues { PlaceMark("unknown", 1) }
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(record.copy(version = record.version.copy(places = invalid)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(record.copy(version = record.version.copy(places = emptyMap())))
        }
    }

    @Test
    fun onlyExplicitTombstonesCanDelete() {
        val tombstone = DriveHike.changed(hike.id, null, live.version, "phone")
        val bytes = codec.encode(tombstone)
        assertThat(codec.decode(hike.id, bytes)).isEqualTo(tombstone)
        val json = unzip(bytes)
        assertThat(json).doesNotContain(hike.title)
        assertThat(json).doesNotContain("outing")
        assertThrows(IllegalArgumentException::class.java) {
            codec.decode(hike.id, zip(json.replace(""","hike":null""", "")))
        }
        assertThrows(IllegalArgumentException::class.java) { codec.encode(live.copy(hike = null)) }
    }

    @Test
    fun aWrongIdNewerVersionDamagedOrIncompleteLineNeverReplacesAGoodCopy() {
        val bytes = codec.encode(live)
        assertThrows(IllegalArgumentException::class.java) { codec.decode("other", bytes) }
        assertThrows(IllegalArgumentException::class.java) { codec.encode(live.copy(format = 2)) }
        assertThrows(IllegalArgumentException::class.java) {
            codec.decode(hike.id, zip(unzip(bytes).replace("Ridge walk", "Different title")))
        }
        assertThrows(IOException::class.java) { codec.decode(hike.id, bytes.copyOf(bytes.size - 5)) }
        assertThrows(IllegalArgumentException::class.java) { codec.sanitized(hike.copy(rawRoutePointCount = 8)) }
    }

    @Test
    fun fullSizeReplacementsAndDuplicateUploadsRetainOnlyTheLatestRevisionInEitherOrder() {
        val replacement = DriveHike.changed(hike.id, hike.copy(customName = "Summit"), live.version, "phone")
        val last = DriveHike.changed(hike.id, hike.copy(customName = "Picnic"), replacement.version, "phone")
        val records = listOf(live, replacement, last, last)
        val limit = records.maxOf { unzip(codec.encode(it)).toByteArray().size.toLong() }
        val small = DriveHikeCodec(EnglishHikeTitleWords, LibraryArchiveLimits(maxHikeRecordBytes = limit))
        for (sequence in listOf(records, records.reversed())) {
            val reader = small.Reader(hike.id)
            for (record in sequence) assertThat(reader.decode(codec.encode(record))).isEqualTo(record)
            assertThat(reader.heads).containsExactly(last.version)
        }
    }

    @Test
    fun twoFullSizeSiblingsFitButRetainedConcurrentDataIsBounded() {
        val siblings = listOf("a", "b", "c").map {
            codec.encode(DriveHike.changed(hike.id, hike.copy(customName = it), live.version, it))
        }
        val limit = siblings.maxOf { unzip(it).toByteArray().size.toLong() }
        val small = DriveHikeCodec(EnglishHikeTitleWords, LibraryArchiveLimits(maxHikeRecordBytes = limit))
        val reader = small.Reader(hike.id)
        reader.decode(siblings.first())
        reader.decode(siblings[1])
        assertThat(reader.heads).hasSize(2)
        assertThrows(IOException::class.java) { reader.decode(siblings.last()) }
    }

    @Test
    fun bothDirectionsBoundExpandedBytes() {
        val small = DriveHikeCodec(EnglishHikeTitleWords, LibraryArchiveLimits(maxHikeRecordBytes = 512))
        assertThrows(IOException::class.java) { small.encode(live) }
        assertThrows(IOException::class.java) { small.decode(hike.id, zip(" ".repeat(6000))) }
    }

    private fun unzip(bytes: ByteArray) = GZIPInputStream(bytes.inputStream()).bufferedReader().use { it.readText() }

    private fun zip(json: String) = ByteArrayOutputStream().apply {
        GZIPOutputStream(this).use { it.write(json.toByteArray()) }
    }.toByteArray()
}
