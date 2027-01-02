package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** A place two versions hold under different marks, each having seen the other's. */
class DrivePlaceRepairTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val spring = ArchivedPlace("spring", 43.0, 17.0, name = "Spring")
    private val hut = ArchivedPlace("hut", 43.1, 17.1, name = "Hut")
    private val trail = ArchivedHike(
        "route",
        "Lake path",
        distanceMeters = 72.0,
        dateEpochMillis = 12L,
        places = listOf(spring, hut)
    )
    private val initial = DriveHike.changed(trail.id, trail, null, "a")

    /** The versions of two phones after one restored and deleted the hike, and the other kept it. */
    private inner class Game(backup: ArchivedHike = trail, start: DriveHike = initial) {
        val restored = delete(start, "a").let { DriveHike.changed(trail.id, backup, it.version, "a") }
        val joined = settle(restored, edit(start, "b") { it.copy(walks = listOf(walk("noon"))) })
        val old = settle(delete(restored, "a"), joined)
        val renamed = edit(old, "a") { it.copy(customName = "Ridge") }
        val walked = edit(joined, "b") { it.copy(walks = it.walks + walk("night")) }
    }

    @Test
    fun aPlaceBothVersionsHoldReturnsUnderItsOwnMarksInTheSameBytesEverywhere() {
        with(Game()) {
            val merged = DriveHike.merge(listOf(renamed, walked))
            assertThat(merged.hike?.places).isEmpty()
            val repaired = settle(renamed, walked)
            assertThat(repaired.hike).isEqualTo(merged.hike?.copy(places = trail.places))
            assertThat(repaired.version.clock - merged.version.clock.keys).hasSize(1)
            assertThat(repaired.version.places.values.toSet()).containsExactly(PlaceMark("a", 3L))
            val bytes = codec.encode(repaired)
            assertThat(codec.decode(trail.id, bytes)).isEqualTo(repaired)
            val published = codec.decode(trail.id, codec.encode(merged))
            for (files in listOf(listOf(walked, renamed), listOf(published), listOf(renamed, published, repaired))) {
                for (replica in listOf("a", "b", "c")) {
                    assertThat(codec.encode(DriveHike.settle(files, null, replica))).isEqualTo(bytes)
                }
            }
            assertThat(codec.encode(DriveHike.settle(listOf(walked), renamed, "a"))).isEqualTo(bytes)
        }
    }

    @Test
    fun aPlaceRemovedOnEitherSideStaysRemoved() {
        with(Game()) {
            for (sides in listOf(remove(renamed, "a") to walked, renamed to remove(walked, "b"))) {
                assertThat(settle(sides.first, sides.second).hike?.places).containsExactly(hut)
                assertThat(settle(sides.second, sides.first).hike?.places).containsExactly(hut)
            }
        }
    }

    @Test
    fun aThirdPhonesRemovalWinsOverBothVersionsAndOverTheirRepair() {
        with(Game()) {
            val repaired = settle(renamed, walked)
            for (removal in listOf(remove(old, "c"), remove(joined, "c"), remove(renamed, "c"), remove(walked, "c"))) {
                val all = settle(renamed, walked, removal)
                assertThat(all.hike?.places).containsExactly(hut)
                assertThat(settle(repaired, removal).hike?.places).containsExactly(hut)
                assertThat(settle(all, repaired).hike?.places).containsExactly(hut)
            }
        }
    }

    @Test
    fun aRemovalBeforeTheRestoreDoesNotReachTheRestoredPlace() {
        with(Game()) {
            val removal = remove(initial, "c")
            // The merge alone keeps the restored place beside such a removal.
            assertThat(DriveHike.merge(listOf(restored, removal)).hike?.places).containsExactly(spring, hut)
            assertThat(settle(renamed, walked, removal).hike?.places).containsExactly(spring, hut).inOrder()
        }
    }

    @Test
    fun theVersionThatLastChangedItsPlacesDecidesWhatThePlaceSays() {
        val dry = spring.copy(name = "Dry spring", latitude = 43.5, note = "No water in August")
        with(Game(backup = trail.copy(places = listOf(dry, hut)))) {
            assertThat(renamed.hike?.places).containsExactly(spring, hut)
            assertThat(walked.hike?.places).containsExactly(dry, hut)
            assertThat(settle(renamed, walked).hike?.places).containsExactly(dry, hut).inOrder()
        }
    }

    @Test
    fun aDeletionThatSawTheJoinAlsoCoversTheRepair() {
        with(Game()) {
            val repaired = settle(renamed, walked)
            val deletion = delete(DriveHike.merge(listOf(renamed, walked)), "c")
            val settled = settle(repaired, deletion)
            assertThat(settled.hike).isNull()
            assertThat(settle(repaired, settled)).isEqualTo(settled)
            val restored = DriveHike.changed(trail.id, trail, settled.version, "b")
            assertThat(settle(repaired, restored)).isEqualTo(restored)
        }
    }

    @Test
    fun repairsOfDifferentJoinsAgree() {
        with(Game()) {
            val style = edit(walked, "c") { it.copy(autoFollowEnabled = false) }
            val both = settle(settle(renamed, walked), settle(renamed, style))
            assertThat(both.hike?.places).isEqualTo(trail.places)
            assertThat(both.hike?.autoFollowEnabled).isFalse()
            assertThat(settle(both, renamed, walked, style)).isEqualTo(both)
            // A phone that goes on from one of the merged versions can lose the place once more.
            val later = edit(renamed, "a") { it.copy(walks = it.walks + walk("dawn")) }
            assertThat(DriveHike.merge(listOf(both, later)).hike?.places).isEmpty()
            val again = settle(both, later)
            assertThat(again.hike?.places).isEqualTo(trail.places)
            assertThat(codec.decode(trail.id, codec.encode(again))).isEqualTo(again)
        }
    }

    @Test
    fun aFullClockIsMergedWithoutTheRepair() {
        for ((writers, places) in listOf(DriveHike.MAX_WRITERS - 1 to 2, DriveHike.MAX_WRITERS to 0)) {
            val others = List(writers - 2) { "phone-$it" to 1L }
            val start = initial.copy(version = initial.version.copy(clock = initial.version.clock + others))
            with(Game(start = start)) {
                val settled = settle(renamed, walked)
                assertWithMessage("$writers").that(settled.hike?.places).hasSize(places)
                assertThat(settled.version.clock).hasSize(DriveHike.MAX_WRITERS)
                assertThat(codec.decode(trail.id, codec.encode(settled))).isEqualTo(settled)
            }
        }
    }

    private fun settle(vararg files: DriveHike) = DriveHike.settle(files.toList(), null, "a")

    private fun walk(id: String) = ArchivedWalk(id, 11L, 14L, 42.0, 3.0)

    private fun delete(base: DriveHike, writer: String) = DriveHike.changed(trail.id, null, base.version, writer)

    private fun edit(base: DriveHike, writer: String, change: (ArchivedHike) -> ArchivedHike) =
        DriveHike.changed(trail.id, change(checkNotNull(base.hike)), base.version, writer)

    private fun remove(base: DriveHike, writer: String) = edit(base, writer) { hike ->
        hike.copy(places = hike.places.filter { it.id != spring.id })
    }
}
