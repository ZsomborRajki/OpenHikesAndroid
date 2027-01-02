package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** A deletion wins over values the app worked out, and over nothing else. */
class DriveHikeSettleTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val trail = ArchivedHike(
        "route",
        "Lake path",
        distanceMeters = 72.0,
        dateEpochMillis = 12L,
        route = List(4) { ArchivedRoutePoint(43.0 + it, 17.0) },
        rawRoutePointCount = 0
    )
    private val measured = trail.copy(surfaceMetersByCategory = mapOf("gravel" to 72.0))
    private val edits = mapOf(
        "name" to measured.copy(customName = "Ridge"),
        "trim" to measured.copy(distanceMeters = 40.0, route = trail.route.take(2), originalRoute = trail.route),
        "follow" to measured.copy(autoFollowEnabled = false),
        "place" to measured.copy(places = listOf(ArchivedPlace("spring", 43.0, 17.0, name = "Spring"))),
        "walk" to measured.copy(walks = listOf(ArchivedWalk("outing", 11L, 14L, 42.0, 3.0)))
    )
    private val initial = DriveHike.changed(trail.id, trail, null, "a")
    private val deleted = DriveHike.changed(trail.id, null, initial.version, "a")

    @Test
    fun theDeletionInDriveStaysAsItIsWhenThisPhoneOnlyDerivedValues() {
        val settled = DriveHike.settle(listOf(deleted), write(measured), "b")
        assertThat(settled).isEqualTo(deleted)
    }

    @Test
    fun aNewDeletionAlsoRetiresDerivedValuesAnotherPhonePublished() {
        val derived = write(measured)
        // An older build joins the same two files into a live hike. Both builds then agree again.
        val revived = DriveHike.merge(listOf(derived, deleted))
        assertThat(revived.hike).isEqualTo(measured)
        for (files in listOf(listOf(derived) to deleted, listOf(derived, deleted) to null, listOf(revived) to null)) {
            val settled = DriveHike.settle(files.first, files.second, "c")
            assertThat(settled.hike).isNull()
            assertThat(codec.decode(trail.id, codec.encode(settled))).isEqualTo(settled)
            assertThat(DriveHike.merge(listOf(revived, derived, deleted, settled))).isEqualTo(settled)
            assertThat(DriveHike.settle(listOf(settled), null, "b")).isEqualTo(settled)
        }
    }

    @Test
    fun anEditTheDeletionNeverSawWinsAlsoBelowDerivedValues() {
        for ((name, hike) in edits) {
            val edit = write(hike)
            val heights = hike.copy(route = hike.route.map { it.copy(elevationMeters = 5.0) })
            val derived = DriveHike.changed(trail.id, heights, edit.version, "c")
            assertThat(derived.version.clock).containsKey(derivedWriter("c"))
            assertWithMessage(name).that(DriveHike.settle(listOf(deleted), edit, "b").hike).isEqualTo(hike)
            assertWithMessage(name).that(DriveHike.settle(listOf(derived), deleted, "a").hike).isEqualTo(heights)
        }
    }

    @Test
    fun aHikeRestoredOverItsDeletionStaysWhateverIsDerivedLater() {
        val restored = DriveHike.changed(trail.id, trail, deleted.version, "b.restore")
        val derived = DriveHike.changed(trail.id, measured, restored.version, "a")
        assertThat(DriveHike.settle(listOf(derived), null, "c")).isEqualTo(derived)
        assertThat(DriveHike.settle(listOf(restored), write(measured), "b").hike).isNotNull()
    }

    @Test
    fun derivedValuesOfAnOlderBuildAreRecognizedOnlyAsTheSingleNextWrite() {
        val older = write(measured).byAnOlderBuild()
        assertThat(older.onlyDerivedSince(initial.version)).isTrue()
        for ((name, hike) in edits) {
            assertWithMessage(name).that(write(hike).onlyDerivedSince(initial.version)).isFalse()
        }
        val renamed = DriveHike.changed(trail.id, trail.copy(customName = "Ridge"), initial.version, "c")
        val undone = DriveHike.changed(trail.id, measured, renamed.version, "c")
        val joined = DriveHike.merge(listOf(older, renamed))
        for (other in listOf(initial, deleted, undone, joined)) {
            assertThat(other.onlyDerivedSince(initial.version)).isFalse()
        }
        assertThat(older.onlyDerivedSince(renamed.version)).isFalse()
        assertThat(older.onlyDerivedSince(deleted.version)).isFalse()
    }

    private fun write(hike: ArchivedHike) = DriveHike.changed(trail.id, hike, initial.version, "b")

    private fun DriveHike.byAnOlderBuild(): DriveHike {
        val sent = checkNotNull(version.asOtherWriter(initial.version))
        val stamp = sent.parts.getValue(HikePart.TRAIL).copy(order = sent.clock.values.sum())
        return copy(version = sent.copy(parts = sent.parts + (HikePart.TRAIL to stamp)))
    }
}
