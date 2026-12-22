package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class RouteEditHeightsTest {
    private val baseMillis = 1_780_000_000_000L

    /** A line of about 110 m legs that rests before its sixth point, and has no heights. */
    private val flat: List<RouteCoordinate> = List(10) { index ->
        RouteCoordinate(
            latitude = 47.71842 + index * 0.001,
            longitude = 12.83177 + if (index in 3..6) 0.001 else 0.0,
            timestampEpochMillis = baseMillis + index * 60_000L,
            boundary = RouteBoundary.PAUSED.takeIf { index == 5 }
        )
    }
    private val filled = flat.mapIndexed { index, point -> point.copy(elevationMeters = 500.0 + index * index) }
    private val distances = RouteTrim.distances(flat)

    @Test
    fun heightsFilledInAreTheOneChangeThatLeavesTheLineTheSame() {
        assertThat(flat.isSameLineAs(flat)).isTrue()
        assertThat(flat.isSameLineAs(filled)).isTrue()
        assertThat(flat.isSameLineAs(filled.replacing(2) { it.copy(elevationMeters = null) })).isTrue()

        val changed = mapOf(
            "a point moved" to filled.replacing(4) { it.copy(longitude = it.longitude + 0.0001) },
            "a point gone" to filled.dropLast(1),
            "a break added" to filled.replacing(3) { it.copy(boundary = RouteBoundary.PAUSED) },
            "a break gone" to filled.replacing(5) { it.copy(boundary = null) },
            "another time" to filled.replacing(3) { it.copy(timestampEpochMillis = baseMillis) },
            "a point drawn" to filled.replacing(3) { it.copy(provenance = RouteProvenance.INFERRED) },
            "a stretch driven" to filled.replacing(3) { it.copy(motion = RouteMotion.NON_PEDESTRIAN) }
        )
        for ((what, stored) in changed) {
            assertWithMessage(what).that(flat.isSameLineAs(stored)).isFalse()
        }
        assertThat(filled.isSameLineAs(filled.replacing(3) { it.copy(elevationMeters = 1.0) })).isFalse()
        assertThat(filled.isSameLineAs(flat)).isFalse()
    }

    @Test
    fun anEditMadeBeforeTheHeightsCameLandsAsOneMadeAfter() {
        val betweenPoints = distances[1] + 40.0..distances[8] - 40.0
        val straight = RoutePath.STRAIGHT
        val edits = mapOf(
            "trimmed on points" to edit(cuts = distances[2]..distances[7]),
            "trimmed between points" to edit(cuts = betweenPoints),
            "straightened" to edit(RouteStep.Replace(distances[6], distances[8], straight)),
            "a stretch taken out" to edit(RouteStep.Pause(distances[6] + 10.0, distances[8] - 10.0)),
            "reversed and trimmed" to edit(RouteStep.Reverse, cuts = betweenPoints),
            "walked back" to edit(RouteStep.OutAndBack),
            "closed" to edit(RouteStep.CloseLoop(straight)),
            "begun elsewhere" to edit(RouteStep.CloseLoop(straight), RouteStep.StartAt(distances[3] + 20.0))
        )
        for ((what, makeEdit) in edits) {
            val before = makeEdit(flat)
            val after = makeEdit(filled)
            assertWithMessage(what).that(before.lacksHeightsOf(filled)).isTrue()
            assertWithMessage(what).that(before.withHeightsOf(RouteEditSources(current = filled))).isEqualTo(after)
        }
    }

    @Test
    fun eachVisitToAPlaceKeepsTheHeightReadForIt() {
        // The way back is read apart from the way out, so the same places have other heights.
        val outAndBack = flat + flat.dropLast(1).reversed().map { it.copy(boundary = null) }
        val stored = outAndBack.mapIndexed { index, point -> point.copy(elevationMeters = 500.0 + index) }
        val along = RouteTrim.distances(outAndBack)
        val wayBack = edit(cuts = along[12]..along.last())

        val landed = wayBack(outAndBack).withHeightsOf(RouteEditSources(current = stored))

        assertThat(landed.route.map { it.elevationMeters }).isEqualTo(stored.drop(12).map { it.elevationMeters })
    }

    @Test
    fun heightsReadSinceAnEarlierEditAreNeverMatchedToAnotherVisitByPlace() {
        val outAndBack = flat + flat.dropLast(1).reversed().map { it.copy(boundary = null) }
        val along = RouteTrim.distances(outAndBack)
        val stored = RouteEditSources(
            current = edit(cuts = 0.0..along[17])(outAndBack).route.mapIndexed { index, point ->
                point.copy(elevationMeters = 500.0 + index)
            },
            saved = outAndBack
        )
        val wayBack = edit(cuts = along[12]..along[17])(outAndBack)

        assertThat(wayBack.withHeightsOf(stored)).isEqualTo(wayBack)
    }

    @Test
    fun aCutMovedAlongALegOfAnEarlierOneLeavesNoEndWithoutAHeight() {
        val first = edit(cuts = distances[1] + 25.0..distances[7])(flat).route
        val stored = RouteEditSources(
            current = first.mapIndexed { index, point -> point.copy(elevationMeters = 500.0 + index) },
            saved = flat
        )
        val tighter = edit(cuts = distances[1] + 50.0..distances[7])(flat)

        assertThat(tighter.withHeightsOf(stored)).isEqualTo(tighter)
    }

    @Test
    fun groundWithoutHeightsLeavesTheWholeLineToBeReadAgain() {
        val path = RoutePath.fromCoordinates(listOf(GeoCoordinate(47.7212, 12.8301), GeoCoordinate(47.7222, 12.8302)))
        val shorter = edit(cuts = distances[2]..distances[7])(flat).route
            .mapIndexed { index, point -> point.copy(elevationMeters = 500.0 + index) }
        val redrawn = edit(RouteStep.Replace(distances[2] + 30.0, distances[4] + 30.0, path))(flat)
        val closed = edit(RouteStep.CloseLoop(path))(flat)
        val widened = edit(cuts = distances[2]..distances[8])(flat)
        val cases = listOf(
            Triple("drawn along another path", redrawn, RouteEditSources(current = filled)),
            Triple("closed along a path", closed, RouteEditSources(current = filled)),
            Triple("given back after an earlier cut", widened, RouteEditSources(current = shorter, saved = flat))
        )
        for ((what, edited, stored) in cases) {
            assertWithMessage(what).that(edited.lacksHeightsOf(stored.current)).isTrue()
            val landed = edited.withHeightsOf(stored)
            assertWithMessage(what).that(landed).isEqualTo(edited)
            assertWithMessage(what).that(HikeElevationFill.needsHeights(landed.route)).isTrue()
        }
    }

    @Test
    fun anEditWithHeightsOfItsOwnOrOfALineWithNoneIsLeftAlone() {
        val trimmed = edit(cuts = distances[2]..distances[7])

        assertThat(trimmed(filled).lacksHeightsOf(filled)).isFalse()
        assertThat(trimmed(flat).lacksHeightsOf(flat)).isFalse()
    }

    /** The edit *Edit Route* builds from a line under these steps and cuts. */
    private fun edit(
        vararg steps: RouteStep,
        cuts: ClosedFloatingPointRange<Double>? = null
    ): (List<RouteCoordinate>) -> EditedLine = { line ->
        val applied = RouteSteps.applying(steps.toList(), line)
        requireNotNull(
            EditedLine.build(
                whole = applied.route,
                distances = RouteTrim.distances(applied.route),
                cuts = EditedLine.Cuts(range = cuts),
                replacing = line,
                steps = EditedLine.Steps(made = steps.toList(), recordedSeconds = applied.recordedSeconds)
            )
        )
    }

    private fun List<RouteCoordinate>.replacing(at: Int, change: (RouteCoordinate) -> RouteCoordinate) =
        mapIndexed { index, point -> if (index == at) change(point) else point }
}
