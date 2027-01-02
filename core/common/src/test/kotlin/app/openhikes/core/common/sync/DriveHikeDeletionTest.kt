package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class DriveHikeDeletionTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val trail = ArchivedHike("route", "Lake path", distanceMeters = 72.0, dateEpochMillis = 12L)
    private val initial = DriveHike.changed(trail.id, trail, null, "a")
    private val removed = change(initial, "a", null)
    private val renamed = change(initial, "b", "Ridge")
    private val mixed = DriveHike.merge(listOf(removed, renamed))
    private val deleted = change(renamed, "b", null)

    @Test
    fun readerMayEvictBothAncestorsWithoutChangingWhichEditsSurvive() {
        val records = listOf(removed, renamed, mixed, deleted)
        for (sequence in listOf(records, records.reversed())) {
            val reader = codec.Reader(trail.id)
            sequence.forEachIndexed { index, record ->
                reader.add(DriveFile("file-$index", trail.id), codec.encode(record))
            }
            val heads = reader.records().values.toList()
            assertThat(heads).containsExactly(mixed, deleted)
            assertThat(DriveHike.merge(heads)).isEqualTo(DriveHike.merge(listOf(removed, deleted)))
        }
    }

    @Test
    fun newerTicksByEitherWriterRemainLiveAndAnUnchangedCopyStaysRetired() {
        val checkpoint = DriveVersion.decode(mixed.version.encode())
        assertThat(DriveHike.changed(trail.id, mixed.hike, checkpoint, "a")).isEqualTo(mixed)
        val newer = change(mixed, "a", "Cairn")
        assertThat(DriveHike.merge(listOf(newer, deleted)).hike).isEqualTo(newer.hike)
        val restored = change(deleted, "b", "Cabin")
        assertThat(DriveHike.merge(listOf(mixed, restored)).hike).isEqualTo(restored.hike)
    }

    @Test
    fun aHikePutBackUnchangedOutlivesADeletionButNoEdit() {
        val back = DriveHike.changed(trail.id, trail, initial.version, "a", back = true)
        assertThat(back.hike).isEqualTo(trail)
        assertThat(back.version.parts).isEqualTo(initial.version.parts)
        codec.encode(back)
        val unseen = change(initial, "b", null)
        assertThat(DriveHike.merge(listOf(back, unseen)).hike).isEqualTo(trail)
        assertThat(DriveHike.merge(listOf(back, renamed)).hike).isEqualTo(renamed.hike)
        assertThat(DriveHike.merge(listOf(back, change(back, "b", null))).hike).isNull()
    }

    @Test
    fun valuesWorkedOutSinceDoNotHideThatAHikeIsBack() {
        val opened = trail.copy(surfaceMetersByCategory = mapOf("gravel" to 72.0))
        val back = DriveHike.changed(trail.id, opened, initial.version, "a", back = true)
        val deletion = change(initial, "b", null)
        assertThat(DriveHike.settle(listOf(deletion), back, "a").hike).isEqualTo(opened)
        assertThat(back.version.parts.mapValues { it.value.order })
            .isEqualTo(initial.version.parts.mapValues { it.value.order })
    }

    @Test
    fun compactedConcurrentEditsRequireADeletionForEach() {
        val other = change(initial, "c", "Forest")
        val both = DriveHike.merge(listOf(mixed, other))
        val one = DriveHike.merge(listOf(both, deleted))
        assertThat(one.hike).isNotNull()
        val last = change(other, "c", null)
        assertThat(DriveHike.merge(listOf(one, last)).hike).isNull()
    }

    @Test
    fun originalCheckpointsKeepTheirFingerprintAndLegacyMixedJoinsFavorLiveData() {
        val json = """{"clock":{"a":1},"parts":{}}"""
        val version = DriveVersion.decode(json)
        assertThat(version.encode()).isEqualTo(json)
        assertThat(version.fingerprint()).isEqualTo("d85b0d843b7fa54f0a895cab934d5372194a2ba71d45bfd0d46013c487556062")
        val legacy = mixed.copy(
            version = mixed.version.copy(retired = emptySet(), branchDigest = null, branches = emptyList())
        )
        assertThat(DriveHike.merge(listOf(legacy, deleted)).hike).isEqualTo(renamed.hike)
        assertThat(legacy.version.fingerprint()).isNotEqualTo(mixed.version.fingerprint())
    }

    @Test
    fun retirementOrderDoesNotChangeTheReceiptAndInvalidMarkersAreRejected() {
        val other = change(initial, "c", null)
        val version = DriveHike.merge(listOf(mixed, other)).version
        assertThat(version.retired).containsExactly("a", "c")
        val reversed = version.copy(retired = linkedSetOf("c", "a"))
        assertThat(reversed.fingerprint()).isEqualTo(version.fingerprint())
        for (invalid in listOf(setOf("unknown"), mixed.version.clock.keys)) {
            assertThrows(IllegalArgumentException::class.java) {
                codec.encode(mixed.copy(version = mixed.version.copy(retired = invalid)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(deleted.copy(version = deleted.version.copy(retired = setOf("b"))))
        }
    }

    private fun change(base: DriveHike, writer: String, name: String?) =
        DriveHike.changed(trail.id, name?.let { trail.copy(customName = it) }, base.version, writer)
}
