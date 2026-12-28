package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class DriveHikeMixedBuildTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val trail = ArchivedHike("route", "Lake path", distanceMeters = 72.0, dateEpochMillis = 12L)
    private val initial = DriveHike.changed(trail.id, trail, null, "a")
    private val renamed = DriveHike.changed(trail.id, trail.copy(customName = "Ridge"), initial.version, "b")
    private val other = DriveHike.changed(trail.id, trail.copy(autoFollowEnabled = false), initial.version, "c")
    private val deleted = DriveHike.changed(trail.id, null, renamed.version, "b")

    @Test
    fun concurrentCompactionsKeepTheSourcesForADeletionInThisOrTheNextListing() {
        val join = DriveHike.merge(listOf(renamed, other))
        val expected = DriveHike.merge(listOf(deleted, other))
        assertThat(expected.hike).isEqualTo(other.hike)
        for (pair in orders(join, legacy(join))) {
            val recovered = read(pair)
            assertThat(recovered).isEqualTo(join)
            assertThat(read(listOf(recovered, deleted))).isEqualTo(expected)
            assertThat(read(pair + deleted)).isEqualTo(expected)
        }
    }

    @Test
    fun concurrentCompactionsOfARenameAndDeletionKeepTheRetirement() {
        val removed = DriveHike.changed(trail.id, null, initial.version, "a")
        val join = DriveHike.merge(listOf(removed, renamed))
        val withoutBranches = join.copy(version = join.version.copy(branchDigest = null, branches = emptyList()))
        for (pair in orders(join, legacy(join)) + orders(join, withoutBranches)) {
            assertThat(read(pair)).isEqualTo(join)
            assertThat(read(listOf(deleted) + pair).hike).isNull()
        }
    }

    @Test
    fun conflictingPayloadsAtTheSameClockDeferEvenWithAnotherHead() {
        val alternate = DriveHike.changed(trail.id, trail.copy(customName = "Hill"), initial.version, "b")
        val join = DriveHike.merge(listOf(renamed, other))
        val conflict = DriveHike.merge(listOf(alternate, other))
        for (pair in orders(join, legacy(conflict))) {
            for (records in listOf(pair, pair + deleted)) {
                val heads = heads(records)
                assertThrows(IllegalArgumentException::class.java) { DriveHike.merge(heads) }
            }
        }
    }

    @Test
    fun identicalDisplaysCannotResolveConflictingSources() {
        val both = trail.copy(customName = "Ridge", autoFollowEnabled = false)
        val alternate = DriveHike.changed(trail.id, both, initial.version, "b")
        val join = DriveHike.merge(listOf(renamed, other))
        val conflict = DriveHike.merge(listOf(alternate, other))
        assertThat(conflict.hike).isEqualTo(join.hike)
        for (pair in orders(join, conflict)) {
            val heads = heads(pair)
            assertThrows(IllegalArgumentException::class.java) { DriveHike.merge(heads) }
        }
    }

    private fun legacy(join: DriveHike) = join.copy(
        version = DriveVersion(join.version.clock, join.version.parts, join.version.places)
    )

    private fun orders(first: DriveHike, second: DriveHike) = listOf(listOf(first, second), listOf(second, first))

    private fun read(records: List<DriveHike>): DriveHike {
        val result = DriveHike.merge(heads(records))
        return codec.decode(trail.id, codec.encode(result))
    }

    private fun heads(records: List<DriveHike>): List<DriveHike> {
        val reader = codec.Reader(trail.id)
        records.forEachIndexed { index, record ->
            reader.add(DriveFile("file-$index", trail.id), codec.encode(record))
        }
        return reader.records().values.toList()
    }
}
