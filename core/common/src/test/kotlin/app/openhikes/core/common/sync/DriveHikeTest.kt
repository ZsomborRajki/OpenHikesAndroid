package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRouteStyle
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.model.TrailWalkEndReason
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import org.junit.Assert.assertThrows
import org.junit.Test

class DriveHikeTest {
    private val trail = ArchivedHike("route", "Lake path", distanceMeters = 72.0, dateEpochMillis = 12L)
    private val initial = DriveHike.changed(trail.id, trail, null, "a")

    @Test
    fun twoOfflineWalksAndIndependentEditsAllSurviveInEitherOrder() {
        val style = ArchivedRouteStyle(widthDp = 5.0)
        val a = edit("a", trail.copy(customName = "Day one", walks = listOf(walk("second"))))
        val b = edit("b", trail.copy(style = style, walks = listOf(walk("first"))))
        val merged = DriveHike.merge(listOf(a, initial, b))
        assertThat(merged).isEqualTo(DriveHike.merge(listOf(b, a)))
        assertThat(merged.hike).isEqualTo(
            trail.copy(customName = "Day one", style = style, walks = listOf(walk("first"), walk("second")))
        )
        assertThat(DriveHike.merge(listOf(merged, a, b, initial, merged))).isEqualTo(merged)
        assertThat(merged.version).isEqualTo(DriveVersion.decode(merged.version.encode()))
    }

    @Test
    fun deletionWinsOverItsAncestorsButNotAnUnseenEdit() {
        val removed = edit("a", null)
        val other = edit("b", trail.copy(customName = "Ridge"))
        assertThat(DriveHike.merge(listOf(removed, initial))).isEqualTo(removed)
        val saved = DriveHike.merge(listOf(removed, other, initial))
        assertThat(saved.hike).isEqualTo(other.hike)
        assertThat(DriveHike.merge(listOf(removed, other, saved))).isEqualTo(saved)
        val laterDeletion = DriveHike.changed(trail.id, null, saved.version, "b")
        assertThat(DriveHike.merge(listOf(saved, initial, laterDeletion, removed))).isEqualTo(laterDeletion)
    }

    @Test
    fun anUnchangedCopyCannotResurrectADeletionOrOutvoteAnEdit() {
        val unchanged = edit("b", trail)
        assertThat(unchanged).isEqualTo(initial)
        assertThat(DriveHike.merge(listOf(unchanged, edit("a", null))).hike).isNull()
        assertThrows(IllegalArgumentException::class.java) { DriveHike.changed(trail.id, null, null, "c") }
    }

    @Test
    fun aRestoredHikeCanFollowADeletion() {
        val removed = edit("a", null)
        val restored = DriveHike.changed(trail.id, trail, removed.version, "b")
        assertThat(DriveHike.merge(listOf(restored, removed, initial))).isEqualTo(restored)
    }

    @Test
    fun concurrentRenamesHaveAStableWinnerAndARepeatedWalkCountsOnce() {
        val walked = trail.copy(walks = listOf(walk("same")))
        val a = edit("a", walked.copy(customName = "Mount"))
        val b = edit("b", walked.copy(customName = "Hill"))
        val merged = DriveHike.merge(listOf(a, b))
        assertThat(merged).isEqualTo(DriveHike.merge(listOf(b, a)))
        assertThat(merged.hike?.walks).containsExactly(walk("same"))
        assertThat(merged.hike?.customName).isAnyOf("Mount", "Hill")
        val later = DriveHike.changed(trail.id, walked.copy(customName = "Peak"), merged.version, "b")
        assertThat(DriveHike.merge(listOf(later, a, b))).isEqualTo(later)
    }

    @Test
    fun editingARecordingUpdatesItsOwnWalkAndKeepsANewWalkFromAnotherPhone() {
        val own = walk("recorded").copy(endReason = TrailWalkEndReason.RECORDED.storedId)
        val saved = trail.copy(walks = listOf(own))
        val base = edit("a", saved)
        val trimmed = own.copy(distanceMeters = 5.0, durationSeconds = 2.5)
        val shorter = saved.copy(distanceMeters = 5.0, walks = listOf(trimmed))
        val extra = walk("evening")
        val updated = saved.copy(walks = listOf(own, extra))
        val a = DriveHike.changed(trail.id, shorter, base.version, "a")
        val b = DriveHike.changed(trail.id, updated, base.version, "b")
        val merged = DriveHike.merge(listOf(a, b))
        assertThat(merged).isEqualTo(DriveHike.merge(listOf(b, a)))
        assertThat(merged.hike?.walks).containsExactly(trimmed, extra)
        assertThat(merged.hike?.distanceMeters).isEqualTo(5.0)
    }

    @Test
    fun aWalkIdCollisionCannotSilentlyOverwriteHistory() {
        val a = edit("a", trail.copy(walks = listOf(walk("same"))))
        val b = edit("b", trail.copy(walks = listOf(walk("same").copy(distanceMeters = 100.0))))
        assertThrows(IOException::class.java) { DriveHike.merge(listOf(a, b)) }
    }

    @Test
    fun deletingOnePlaceKeepsAnUnseenAdditionAndAnEditOfAnotherPlace() {
        val spring = ArchivedPlace("spring", 43.2, 17.3)
        val hut = spring.copy(id = "hut")
        val bench = spring.copy(id = "bench")
        val base = edit("a", trail.copy(places = listOf(spring, hut)))
        val renamed = hut.copy(name = "Lodge")
        val a = DriveHike.changed(trail.id, trail.copy(places = listOf(hut)), base.version, "a")
        val b = DriveHike.changed(trail.id, trail.copy(places = listOf(spring, renamed, bench)), base.version, "b")
        val merged = DriveHike.merge(listOf(a, b))
        assertThat(merged).isEqualTo(DriveHike.merge(listOf(b, a)))
        assertThat(merged.hike?.places).containsExactly(renamed, bench)
        val removed = DriveHike.changed(trail.id, trail, base.version, "c")
        assertThat(DriveHike.merge(listOf(merged, removed)).hike?.places).containsExactly(renamed, bench)
    }

    @Test
    fun deletingOneWritersPlaceKeepsUnseenWritesAfterCompaction() {
        val spring = ArchivedPlace("spring", 43.2, 17.3)
        val base = edit("base", trail.copy(places = listOf(spring)))
        fun change(writer: String, name: String): DriveHike {
            val hike = trail.copy(places = listOf(spring.copy(name = name)))
            return DriveHike.changed(trail.id, hike, base.version, writer)
        }
        val a = change("a", "Cold spring")
        for (b in listOf(change("b", "Cold spring"), change("b", "Fountain"))) {
            val compacted = DriveHike.merge(listOf(a, b))
            assertThat(DriveHike.merge(listOf(b, a))).isEqualTo(compacted)
            for ((removed, kept) in listOf(a to b, b to a)) {
                val writer = if (removed == a) "a" else "b"
                val deletion = DriveHike.changed(trail.id, trail, removed.version, writer)
                val direct = DriveHike.merge(listOf(a, b, deletion))
                assertThat(direct.hike).isEqualTo(kept.hike)
                assertThat(DriveHike.merge(listOf(compacted, deletion))).isEqualTo(direct)
                assertThat(DriveHike.merge(listOf(deletion, compacted))).isEqualTo(direct)
            }
            val removed = DriveHike.changed(trail.id, trail, compacted.version, "c")
            assertThat(DriveHike.merge(listOf(a, b, removed)).hike?.places).isEmpty()
        }
    }

    private fun edit(writer: String, hike: ArchivedHike?) = DriveHike.changed(trail.id, hike, initial.version, writer)

    private fun walk(id: String) = ArchivedWalk(id, 50L, 100L, 10.0, 5.0)
}
