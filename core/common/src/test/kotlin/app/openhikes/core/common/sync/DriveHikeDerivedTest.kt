package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DriveHikeDerivedTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val recording = ArchivedWalk(
        "recorded",
        startedAtEpochMillis = 1L,
        endedAtEpochMillis = 9L,
        distanceMeters = 72.0,
        durationSeconds = 8.0,
        endReason = TrailWalkEndReason.RECORDED.storedId
    )
    private val trail = ArchivedHike(
        "route",
        "Lake path",
        distanceMeters = 72.0,
        dateEpochMillis = 12L,
        route = List(4) { ArchivedRoutePoint(43.0 + it, 17.0) },
        rawRoutePointCount = 0,
        walks = listOf(recording)
    )
    private val trimmed = trail.copy(
        distanceMeters = 40.0,
        route = trail.route.take(2),
        originalRoute = trail.route,
        walks = listOf(recording.copy(distanceMeters = 40.0))
    )
    private val initial = DriveHike.changed(trail.id, trail, null, "a")

    @Test
    fun aTrimOutranksAnyValuesDerivedForTheUntrimmedLine() {
        val trim = edit("a", trimmed)
        for (seed in SEEDS) {
            for (derived in derivations(trail, seed)) {
                val joined = settled(trim, edit("b", derived))
                assertThat(joined.hike).isEqualTo(trimmed)
                assertThat(joined.version.parts[HikePart.TRAIL]).isEqualTo(trim.version.parts[HikePart.TRAIL])
            }
        }
    }

    @Test
    fun valuesDerivedForTheTrimmedLineStayWithIt() {
        val trim = edit("a", trimmed)
        for (seed in SEEDS) {
            val measured = surfaces(trimmed, seed)
            val a = DriveHike.changed(trail.id, measured, trim.version, "a")
            assertThat(settled(a, edit("b", both(trail, seed))).hike).isEqualTo(measured)
        }
    }

    @Test
    fun derivedValuesArePublishedWithoutTheOrderOfAnEdit() {
        for (derived in derivations(trail, 3)) {
            val saved = edit("b", derived)
            val stamp = saved.version.parts.getValue(HikePart.TRAIL)
            assertThat(saved.version.clock).isEqualTo(mapOf("a" to 1L, derivedWriter("b") to 1L))
            assertThat(stamp.order).isEqualTo(1L)
            assertThat(stamp.digest).isNotEqualTo(initial.version.parts.getValue(HikePart.TRAIL).digest)
            assertThat(DriveHike.merge(listOf(initial, saved))).isEqualTo(saved)
        }
        val first = edit("b", surfaces(trail, 3))
        val second = DriveHike.changed(trail.id, both(trail, 3), first.version, "b")
        assertThat(second.version.parts.getValue(HikePart.TRAIL).order).isEqualTo(1L)
    }

    @Test
    fun anEditOnThePhoneThatDerivedValuesKeepsTheOrderOfAnEdit() {
        val derived = surfaces(trail, 5)
        val saved = edit("b", derived)
        val cut = trimmed.copy(customName = "Short")
        val edited = listOf(edit("b", cut), edit("b", heights(cut, 5)))
        val later = DriveHike.changed(trail.id, cut, saved.version, "b")
        assertThat(edited.map { it.order() }).containsExactly(2L, 2L)
        assertThat(later.order()).isEqualTo(3L)
        for (seed in SEEDS) {
            for (write in edited + later) {
                assertThat(settled(write, edit("a", both(trail, seed))).hike).isEqualTo(write.hike)
            }
        }
        // A rename alongside the derived values does not turn them into a route edit.
        val renamed = edit("b", derived.copy(customName = "Ridge"))
        assertThat(renamed.order()).isEqualTo(1L)
        assertThat(renamed.version.clock).isEqualTo(mapOf("a" to 1L, "b" to 1L))
        assertThat(renamed.version.parts.getValue(HikePart.NAME).order).isEqualTo(2L)
        assertThat(settled(renamed, edit("a", trimmed)).hike).isEqualTo(trimmed.copy(customName = "Ridge"))
    }

    @Test
    fun replacingOrRemovingValuesALineAlreadyHadIsStillAnEdit() {
        val base = DriveHike.changed(trail.id, both(trail, 1), null, "a")
        for (next in listOf(trail, surfaces(trail, 1), heights(trail, 1), both(trail, 2))) {
            assertThat(DriveHike.changed(trail.id, next, base.version, "b").order()).isEqualTo(2L)
        }
    }

    @Test
    fun twoPhonesThatOnlyDeriveValuesSettleOnOneOfThem() {
        for (seed in SEEDS) {
            for ((mine, theirs) in derivations(trail, seed).zip(derivations(trail, seed + 1).reversed())) {
                val joined = settled(edit("a", mine), edit("b", theirs))
                assertThat(joined.hike).isAnyOf(mine, theirs)
                assertThat(DriveHike.changed(trail.id, joined.hike, joined.version, "b")).isEqualTo(joined)
            }
        }
    }

    @Test
    fun valuesAnOlderBuildPublishedAsAnEditAreNotPublishedAgain() {
        val derived = both(trail, 7)
        val saved = edit("b", derived)
        val stamp = saved.version.parts.getValue(HikePart.TRAIL).copy(order = 2L)
        val older = saved.copy(version = saved.version.copy(parts = saved.version.parts + (HikePart.TRAIL to stamp)))
        assertThat(codec.decode(trail.id, codec.encode(older))).isEqualTo(older)
        assertThat(DriveHike.changed(trail.id, derived, older.version, "a")).isEqualTo(older)
    }

    private fun DriveHike.order() = version.parts.getValue(HikePart.TRAIL).order

    private fun edit(writer: String, hike: ArchivedHike) = DriveHike.changed(trail.id, hike, initial.version, writer)

    /** Every reader rebuilds a join from its branches, so encoding it checks what other phones accept. */
    private fun settled(first: DriveHike, second: DriveHike): DriveHike {
        val joined = DriveHike.merge(listOf(first, second))
        assertThat(DriveHike.merge(listOf(second, first))).isEqualTo(joined)
        assertThat(codec.decode(trail.id, codec.encode(joined))).isEqualTo(joined)
        return joined
    }

    private fun derivations(hike: ArchivedHike, seed: Int) =
        listOf(surfaces(hike, seed), heights(hike, seed), both(hike, seed))

    private fun both(hike: ArchivedHike, seed: Int) = heights(surfaces(hike, seed), seed)

    private fun surfaces(hike: ArchivedHike, seed: Int) = hike.copy(
        surfaceMetersByCategory = mapOf("gravel" to 10.0 + seed),
        difficultyMetersByGrade = mapOf("t1" to 20.0 + seed)
    )

    private fun heights(hike: ArchivedHike, seed: Int) =
        hike.copy(route = hike.route.mapIndexed { index, point -> point.copy(elevationMeters = 100.0 * seed + index) })

    private companion object {
        // Enough values that a tie broken by digest could not keep the trim every time.
        val SEEDS = 1..24
    }
}
