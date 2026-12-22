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
    fun heightsReadSinceAnEarlierEditStayWithTheVisitTheyWereReadFor() {
        val outAndBack = flat + flat.dropLast(1).reversed().map { it.copy(boundary = null) }
        val along = RouteTrim.distances(outAndBack)
        val stored = filledAfter(edit(cuts = 0.0..along[17])(outAndBack), original = outAndBack)
        val wayBack = edit(cuts = along[12]..along[17])(outAndBack)

        assertThat(wayBack.withHeightsOf(stored).route).isEqualTo(
            wayBack.route.mapIndexed { index, point -> point.copy(elevationMeters = 900.0 + 12 + index) }
        )
    }

    @Test
    fun aCutMovedAlongALegOfAnEarlierOneLeavesNoEndWithoutAHeight() {
        val stored = filledAfter(edit(cuts = distances[1] + 25.0..distances[7])(flat), original = flat)
        val tighter = edit(cuts = distances[1] + 50.0..distances[7])(flat)

        assertThat(tighter.withHeightsOf(stored)).isEqualTo(tighter)
    }

    @Test
    fun aStretchDrawnBeforeItsHeightsWereReadKeepsThemInTheNextEdit() {
        val whole = edit(reroute)(filled).route
        val along = RouteTrim.distances(whole)
        val drawn = whole.indexOfFirst { it.coordinate == detour[1] }
        val insideTheDetour = 0.0..along[drawn] + 20.0
        // What was saved first, and the edit made of it next.
        val cases = mapOf(
            "the end pulled in" to (edit(reroute) to edit(reroute, cuts = 0.0..along[7])),
            "the end pulled into the stretch" to (edit(reroute) to edit(reroute, cuts = insideTheDetour)),
            "a cut in the stretch left where it was" to
                (edit(reroute, cuts = insideTheDetour) to edit(reroute, cuts = along[1]..insideTheDetour.endInclusive)),
            "a step after a cut in the stretch" to
                (
                    edit(reroute, cuts = insideTheDetour) to
                        edit(reroute, RouteStep.Trim(0.0, insideTheDetour.endInclusive), RouteStep.Reverse)
                    ),
            "turned around" to (edit(reroute) to edit(reroute, RouteStep.Reverse)),
            "a later step undone" to (edit(reroute, RouteStep.Reverse) to edit(reroute))
        )
        for ((what, edits) in cases) {
            val (first, next) = edits
            val stored = filledAfter(first(filled), original = filled)
            val edited = next(filled)
            assertWithMessage(what).that(edited.lacksHeightsOf(stored.current)).isTrue()

            val landed = edited.withHeightsOf(stored)

            assertWithMessage(what).that(edited.route.isSameLineAs(landed.route)).isTrue()
            assertWithMessage(what).that(landed.route.none { it.elevationMeters == null }).isTrue()
            val read = stored.current.associate { it.coordinate to it.elevationMeters }
            for (point in landed.route.filter { it.coordinate in detour }) {
                assertWithMessage(what).that(point.elevationMeters).isEqualTo(read[point.coordinate])
            }
        }
    }

    @Test
    fun aDrawnStretchWalkedBothWaysKeepsTheHeightsOfEachWay() {
        val both = arrayOf(reroute, RouteStep.OutAndBack)
        val stored = filledAfter(edit(*both)(filled), original = filled)
        val along = RouteTrim.distances(stored.current)

        val landed = edit(*both, cuts = along[1]..along.last())(filled).withHeightsOf(stored)

        val drawn = stored.current.drop(1).filter { it.coordinate in detour }
        assertThat(drawn).hasSize(2 * detour.size)
        assertThat(landed.route.filter { it.coordinate in detour }.map { it.elevationMeters })
            .isEqualTo(drawn.map { it.elevationMeters })
    }

    @Test
    fun aNewGapInHeightsThePageReadLeavesTheWholeLineToBeReadAgain() {
        val along = RouteTrim.distances(edit(reroute)(filled).route)
        val another = RouteStep.Replace(
            along[7],
            along[8],
            RoutePath.fromCoordinates(listOf(GeoCoordinate(47.7259, 12.83)))
        )
        val whole = filledAfter(edit(reroute)(filled), original = filled)
        val cut = filledAfter(edit(reroute, cuts = 0.0..along[3])(filled), original = filled)
        val cases = mapOf(
            "a second stretch redrawn" to edit(reroute, another)(filled).withHeightsOf(whole),
            "an earlier cut in the stretch given back" to edit(reroute)(filled).withHeightsOf(cut)
        )
        for ((what, landed) in cases) {
            assertWithMessage(what).that(HikeElevationFill.needsHeights(landed.route)).isTrue()
        }
    }

    @Test
    fun heightsThatMayHaveBeenRecordedAreNeitherTakenAwayNorMixedWithThePages() {
        // A hike that had its heights before its first edit: nothing was ever read for the new stretch.
        val rerouted = edit(reroute)(filled)
        val gap = RouteEditSources(current = rerouted.route, saved = filled, edit = rerouted.record())
        val trimmed = edit(reroute, cuts = 0.0..distances[7])(filled)
        assertThat(trimmed.lacksHeightsOf(gap.current)).isTrue()
        assertThat(trimmed.withHeightsOf(gap)).isEqualTo(trimmed)

        // Cut down to the new stretch, it was a line without heights, and the page read some for that.
        val along = RouteTrim.distances(rerouted.route)
        val drawn = rerouted.route.indexOfFirst { it.coordinate == detour[0] }
        val stretch = filledAfter(edit(reroute, cuts = along[drawn]..along[drawn + 1])(filled), original = filled)
        assertThat(rerouted.withHeightsOf(stretch)).isEqualTo(rerouted)
    }

    @Test
    fun aGapTheStoredLineHasIsNoReasonToDropItsHeights() {
        val stored = filled.replacing(4) { it.copy(elevationMeters = null) }

        val landed = edit(cuts = distances[2]..distances[7])(flat).withHeightsOf(RouteEditSources(current = stored))

        assertThat(landed.route.map { it.elevationMeters }).isEqualTo(stored.subList(2, 8).map { it.elevationMeters })
    }

    @Test
    fun anotherAnswerToACheckTakesNoHeightsFromTheLineBefore() {
        val check = RouteCheck(
            id = 1,
            kind = RouteCheck.Kind.AMBIGUOUS,
            savedChoice = RouteCheck.Choice.Gps,
            savedRange = RouteIndexRange(6, 9),
            rawRange = RouteIndexRange(0, 1),
            alternatives = listOf(RouteCheck.Alternative(1, listOf(flat[6], flat[8], flat[9])))
        )
        val pieces = listOf(RouteAssembly.Piece.Kept(RouteIndexRange(0, 5)), RouteAssembly.Piece.Check(1))
        val saved = RouteAssembly(pieces, listOf(check))
        val answered = RouteAssembly(pieces, listOf(check.copy(choice = RouteCheck.Choice.Alternative(1))))
        val first = edit(reroute)(filled).copy(assembly = saved)
        val stored = filledAfter(first, original = filled)

        val same = edit(reroute, cuts = 0.0..distances[7])(filled).copy(assembly = saved.looked)
        assertThat(same.withHeightsOf(stored).route.none { it.elevationMeters == null }).isTrue()
        val whole = stored.whole(answered).route
        val other = edit(reroute)(whole).copy(assembly = answered)
        assertThat(HikeElevationFill.needsHeights(other.withHeightsOf(stored).route)).isTrue()
    }

    @Test
    fun groundWithoutHeightsLeavesTheWholeLineToBeReadAgain() {
        val path = RoutePath.fromCoordinates(listOf(GeoCoordinate(47.7212, 12.8301), GeoCoordinate(47.7222, 12.8302)))
        val shorter = filledAfter(edit(cuts = distances[2]..distances[7])(flat), original = flat)
        val redrawn = edit(RouteStep.Replace(distances[2] + 30.0, distances[4] + 30.0, path))(flat)
        val closed = edit(RouteStep.CloseLoop(path))(flat)
        val widened = edit(cuts = distances[2]..distances[8])(flat)
        val cases = listOf(
            Triple("drawn along another path", redrawn, RouteEditSources(current = filled)),
            Triple("closed along a path", closed, RouteEditSources(current = filled)),
            Triple("given back after an earlier cut", widened, shorter)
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

    /** Another way from the third point to the fifth. */
    private val detour = listOf(GeoCoordinate(47.7207, 12.8311), GeoCoordinate(47.7217, 12.8312))
    private val reroute = RouteStep.Replace(distances[2], distances[4], RoutePath.fromCoordinates(detour))

    /** The hike as stored once [first] was saved from [original] without heights, and the page read them for it. */
    private fun filledAfter(first: EditedLine, original: List<RouteCoordinate>) = RouteEditSources(
        current = first.route.mapIndexed { index, point -> point.copy(elevationMeters = 900.0 + index) },
        saved = original,
        edit = first.record()
    )

    private fun EditedLine.record() = RouteEdit(
        original = RouteEdit.Original(distanceMeters = 0.0, dateEpochMillis = baseMillis),
        assembly = assembly,
        trimStartMeters = cuts.range?.start,
        trimEndMeters = cuts.range?.endInclusive,
        steps = steps,
        lineRevision = revision
    )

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
