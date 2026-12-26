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
            sequence.forEachIndexed { index, record ->
                reader.add(DriveFile("file-$index", hike.id), codec.encode(record))
            }
            assertThat(reader.records().values).containsExactly(last)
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
        reader.add(DriveFile("a", hike.id), siblings.first())
        reader.add(DriveFile("b", hike.id), siblings[1])
        assertThat(reader.records()).hasSize(2)
        reader.add(DriveFile("c", hike.id), siblings.last())
        assertThrows(IOException::class.java) { reader.missing() }
    }

    @Test
    fun aJoinedFileListedAfterThreeOversizeSiblingsNeedsNoSecondRead() {
        val siblings = listOf("a", "b", "c").map {
            DriveHike.changed(hike.id, hike.copy(customName = it), live.version, it)
        }
        val joined = DriveHike.merge(siblings)
        val all = siblings + joined + DriveHike.merge(siblings.reversed())
        val limit = all.maxOf { unzip(codec.encode(it)).toByteArray().size.toLong() }
        val small = DriveHikeCodec(EnglishHikeTitleWords, LibraryArchiveLimits(maxHikeRecordBytes = limit))
        for (sequence in listOf(all, all.reversed())) {
            val reader = small.Reader(hike.id)
            sequence.forEachIndexed { index, record ->
                reader.add(DriveFile("file-$index", hike.id), codec.encode(record))
            }
            assertThat(reader.missing()).isEmpty()
            assertThat(reader.records().values).containsExactly(joined)
        }
    }

    @Test
    fun onlyAnEvictedSiblingThatStillSurvivesNeedsAnotherRead() {
        val siblings = listOf("a", "b", "c").map {
            DriveHike.changed(hike.id, hike.copy(customName = it), live.version, it)
        }
        val joined = DriveHike.merge(siblings.take(2))
        val all = siblings + joined
        val limit = all.maxOf { unzip(codec.encode(it)).toByteArray().size.toLong() }
        val small = DriveHikeCodec(EnglishHikeTitleWords, LibraryArchiveLimits(maxHikeRecordBytes = limit))
        val reader = small.Reader(hike.id)
        all.forEachIndexed { index, record -> reader.add(DriveFile("file-$index", hike.id), codec.encode(record)) }
        val missing = DriveFile("file-2", hike.id)
        assertThat(reader.missing()).containsExactly(missing)
        reader.restore(missing, codec.encode(siblings.last()))
        assertThat(reader.records().values).containsExactly(joined, siblings.last())
    }

    @Test
    fun concurrentPlaceNotesSurviveCheckpointAndWireRoundTripsOnlyUntilResolved() {
        val place = ArchivedPlace("spring", 43.2, 17.3)
        val edits = listOf("a", "b").map {
            DriveHike.changed(hike.id, hike.copy(places = listOf(place.copy(note = it))), live.version, it)
        }
        val merged = DriveHike.merge(edits)
        val restored = codec.decode(hike.id, codec.encode(merged))
        val version = DriveVersion.decode(restored.version.encode())
        assertThat(version.places.values.single().alternatives).hasSize(1)
        val renamed = checkNotNull(restored.hike).copy(customName = "Lake")
        val kept = DriveHike.changed(hike.id, renamed, version, "c")
        assertThat(kept.version.places).isEqualTo(version.places)
        val removed = DriveHike.changed(hike.id, hike, kept.version, "c")
        assertThat(removed.version.places).isEmpty()
        val resolved = DriveHike.changed(hike.id, hike.copy(places = listOf(place)), kept.version, "c")
        assertThat(resolved.version.places.values.single().alternatives).isEmpty()
    }

    @Test
    fun alternativesCannotSmuggleAnUnrelatedPlaceOrReuseAnObservedWriter() {
        val place = ArchivedPlace("spring", 43.2, 17.3)
        val edits = listOf("a", "b").map {
            DriveHike.changed(hike.id, hike.copy(places = listOf(place.copy(note = it))), live.version, it)
        }
        val merged = DriveHike.merge(edits)
        val mark = merged.version.places.values.single()
        val alternative = mark.alternatives.single()
        for (invalid in listOf(
            alternative.copy(place = alternative.place.copy(id = "other")),
            alternative.copy(writes = mark.writes())
        )) {
            val marks = merged.version.places.mapValues { mark.copy(alternatives = listOf(invalid)) }
            assertThrows(IllegalArgumentException::class.java) {
                codec.encode(merged.copy(version = merged.version.copy(places = marks)))
            }
        }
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
