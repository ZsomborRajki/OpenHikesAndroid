package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPhoto
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class DriveHikeBranchTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val trail = ArchivedHike("route", "Lake path", distanceMeters = 72.0, dateEpochMillis = 12L)
    private val initial = DriveHike.changed(trail.id, trail, null, "a")
    private val b = branch("b", trail.copy(customName = "Summit"))
    private val c = branch("c", trail.copy(autoFollowEnabled = false))
    private val d = branch("d", trail.copy(title = "Ridge"))

    @Test
    fun deletingOneBranchAfterCompactionLeavesOnlyTheUnseenEdits() {
        for ((removed, kept) in listOf(b to c, c to b, b to d, d to b)) {
            val deletion = DriveHike.changed(trail.id, null, removed.version, "other")
            val expected = merge(removed, kept, deletion)
            assertThat(expected.hike).isEqualTo(kept.hike)
            assertThat(merge(roundTrip(merge(removed, kept)), deletion)).isEqualTo(expected)
            assertThat(merge(removed, roundTrip(merge(kept, deletion)))).isEqualTo(expected)
        }
    }

    @Test
    fun overlappingJoinsAndReaderEvictionPreserveTheSameOrderAndReceipt() {
        val expected = merge(b, c, d)
        assertThat(codec.encode(merge(c, d, b))).isEqualTo(codec.encode(expected))
        val reader = codec.Reader(trail.id)
        val all = listOf(b, c, d, merge(b, c), merge(c, d))
        all.forEachIndexed { index, record ->
            reader.add(DriveFile("file-$index", trail.id), codec.encode(record))
        }
        val actual = DriveHike.merge(reader.records().values.toList())
        assertThat(actual).isEqualTo(expected)
        assertThat(actual.version.fingerprint()).isEqualTo(expected.version.fingerprint())
    }

    @Test
    fun checkpointBindsTheHiddenLineWithoutKeepingItAndANewEditResolvesIt() {
        val joined = roundTrip(merge(b, d))
        val json = joined.version.checkpoint()
        assertThat(json).doesNotContain("Lake path")
        assertThat(json).doesNotContain("Summit")
        assertThat(json).doesNotContain("Ridge")
        val version = DriveVersion.decode(json)
        assertThat(version.needsBranches).isTrue()
        assertThat(version.fingerprint()).isEqualTo(joined.version.fingerprint())
        val edited = checkNotNull(joined.hike).copy(customName = "Day two")
        val changed = DriveHike.changed(trail.id, edited, version, "e")
        assertThat(changed.version.branches).isEmpty()
        val deletion = DriveHike.changed(trail.id, null, d.version, "d")
        assertThat(roundTrip(merge(changed, deletion)).hike).isEqualTo(edited)
    }

    @Test
    fun competingEditsToOneLineKeepItOnceAndRestoreItsRecordingAfterALaterDeletion() {
        val own = ArchivedWalk("original", 1L, 501L, 72.0, 0.5, endReason = TrailWalkEndReason.RECORDED.storedId)
        val route = List(4) { ArchivedRoutePoint(47.0 + it * 0.001, 11.0) }
        val original = trail.copy(route = route, walks = listOf(own))
        val base = DriveHike.changed(trail.id, original, null, "a")
        val renamed = DriveHike.changed(trail.id, original.copy(customName = "Lake"), base.version, "b")
        val followed = DriveHike.changed(trail.id, original.copy(autoFollowEnabled = false), base.version, "c")
        val trimmed = original.copy(route = route.dropLast(1), walks = listOf(own.copy(distanceMeters = 55.0)))
        val edit = DriveHike.changed(trail.id, trimmed, base.version, "d")

        val compacted = roundTrip(merge(renamed, followed, edit))
        assertThat(compacted.hike?.route).isEqualTo(trimmed.route)
        assertThat(compacted.version.branches.mapNotNull { it.line }).hasSize(1)
        assertThat(compacted.version.branches.mapNotNull { it.lineRef })
            .containsExactly(base.version.parts.getValue(HikePart.TRAIL).digest)
        assertThat(codec.encode(merge(edit, followed, renamed))).isEqualTo(codec.encode(compacted))
        val deleted = DriveHike.changed(trail.id, null, edit.version, "d")
        val restored = roundTrip(merge(compacted, deleted))
        assertThat(restored.hike).isEqualTo(merge(renamed, followed).hike)
        assertThat(restored.hike?.walks).containsExactly(own)
    }

    @Test
    fun neitherMissingNorAlteredCompetingDataCanBeAccepted() {
        val joined = merge(b, d)
        val version = joined.version
        val branch = version.branches.single { it.line != null }
        val line = checkNotNull(branch.line)
        val other = version.branches.single { it.line == null }
        for (invalid in listOf(
            emptyList(),
            listOf(other, other),
            listOf(other, branch.copy(clock = version.clock)),
            listOf(other, branch.copy(walks = listOf("absent"))),
            listOf(other, branch.copy(line = null, lineRef = "missing")),
            listOf(other, branch.copy(lineRef = "ignored")),
            listOf(other, branch.copy(line = line.copy(title = "Different"))),
            listOf(other, branch.copy(line = line.copy(photos = listOf(ArchivedPhoto("private", 0L)))))
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                codec.encode(joined.copy(version = version.copy(branches = invalid)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(joined.copy(version = version.copy(branchDigest = "altered")))
        }
    }

    private fun merge(vararg records: DriveHike) = DriveHike.merge(records.toList())

    private fun roundTrip(record: DriveHike) = codec.decode(trail.id, codec.encode(record))

    private fun branch(writer: String, hike: ArchivedHike): DriveHike {
        val place = ArchivedPlace(writer, 43.2, 17.3)
        val walk = ArchivedWalk(writer, 50L, 100L, 10.0, 5.0)
        return DriveHike.changed(
            trail.id,
            hike.copy(places = listOf(place), walks = listOf(walk)),
            initial.version,
            writer
        )
    }
}
