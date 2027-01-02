package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedRouteStyle
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class DriveRestoreTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val trail = ArchivedHike(
        "route",
        "Lake path",
        distanceMeters = 72.0,
        dateEpochMillis = 12L,
        route = List(4) { ArchivedRoutePoint(43.0 + it, 17.0) },
        rawRoutePointCount = 0
    )
    private val trimmed = trail.copy(distanceMeters = 40.0, route = trail.route.take(2), originalRoute = trail.route)
    private val edits = listOf<(ArchivedHike) -> ArchivedHike>(
        { it.copy(customName = "Ridge") },
        { it.copy(style = ArchivedRouteStyle(tintHex = "#112233")) },
        { it.copy(autoFollowEnabled = false) },
        { trimmed.copy(customName = it.customName) }
    )
    private val initial = DriveHike.changed(trail.id, trail, null, "a")
    private val deleted = DriveHike.changed(trail.id, null, initial.version, "a")

    @Test
    fun whatOnlyOneSideChangedWinsOnEitherSide() {
        val walk = ArchivedWalk("outing", 11L, 14L, 42.0, 3.0)
        val place = ArchivedPlace("spring", 43.0, 17.0, name = "Spring")
        for ((index, edit) in edits.withIndex()) {
            val theirs = brought(edit(trail).copy(places = listOf(place)))
            val live = joined(theirs, trail.copy(walks = listOf(walk)))
            assertWithMessage(
                "live $index"
            ).that(live).isEqualTo(edit(trail).copy(places = listOf(place), walks = listOf(walk)))
            // Later edits of other things on the other phone must not outrank this one either.
            var busy = brought(trail)
            repeat(5) { busy = DriveHike.changed(trail.id, trail.copy(customName = "Draft $it"), busy.version, "b") }
            busy = DriveHike.changed(trail.id, trail, busy.version, "b")
            assertWithMessage("restored $index").that(joined(busy, edit(trail))).isEqualTo(edit(trail))
        }
    }

    @Test
    fun differentValuesOnBothSidesAreLeftToTheHiker() {
        val named = trail.copy(customName = "Ridge")
        val place = ArchivedPlace("spring", 43.0, 17.0, name = "Spring")
        val pairs = listOf(
            named to trail.copy(customName = "Summit"),
            trimmed to trail.copy(distanceMeters = 20.0, route = trail.route.take(3), originalRoute = trail.route),
            trail.copy(places = listOf(place)) to trail.copy(places = listOf(place.copy(name = "Dry spring")))
        )
        for ((theirs, restored) in pairs) {
            assertThat(restoredBeside(restored, deleted.version, brought(theirs), "c")).isNull()
        }
    }

    @Test
    fun valuesTheAppDerivedAreNoDifference() {
        val measured = trail.copy(surfaceMetersByCategory = mapOf("gravel" to 72.0))
        assertThat(joined(brought(measured), trail.copy(customName = "Ridge"))?.customName).isEqualTo("Ridge")
        val otherwise = trail.copy(surfaceMetersByCategory = mapOf("asphalt" to 72.0), customName = "Ridge")
        assertThat(joined(brought(measured), otherwise)?.customName).isEqualTo("Ridge")
        assertThat(joined(brought(trail), measured.copy(customName = "Ridge"))?.customName).isEqualTo("Ridge")
    }

    @Test
    fun heightsFilledBeforeATrimAreNoDifference() {
        val filled = trail.route.map { it.copy(elevationMeters = 5.0) }
        val cut = trimmed.copy(route = filled.take(2), originalRoute = filled)
        assertThat(joined(brought(cut), trail)).isEqualTo(cut)
        assertThat(joined(brought(trail), cut)).isEqualTo(cut)
    }

    /** An edit the deletion never saw, already joined with it. */
    private fun brought(hike: ArchivedHike): DriveHike {
        val edit = if (hike == trail) {
            DriveHike.changed(trail.id, hike, deleted.version, "b")
        } else {
            DriveHike.changed(trail.id, hike, initial.version, "b")
        }
        return DriveHike.merge(listOf(edit, deleted))
    }

    private fun joined(live: DriveHike, restored: ArchivedHike): ArchivedHike? {
        val record = checkNotNull(restoredBeside(restored, deleted.version, live, "c"))
        assertThat(codec.decode(trail.id, codec.encode(record))).isEqualTo(record)
        val joined = DriveHike.merge(listOf(live, record))
        assertThat(codec.decode(trail.id, codec.encode(joined))).isEqualTo(joined)
        return joined.hike
    }
}
