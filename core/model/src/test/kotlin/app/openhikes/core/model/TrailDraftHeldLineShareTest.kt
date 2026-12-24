package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Which part of which drawn line a leg gets when more than one could be meant: two lines between the
 * same stops, stops in another order, and a way out and back that passes a stop twice.
 */
class TrailDraftHeldLineShareTest {
    private val engine = TrailDraftEngine()
    private val drawing = TrailDraftDrawing(engine)

    // A line north and then east, and a path beside it, a few meters off.
    private val start = GeoCoordinate(47.0, 12.0)
    private val bend = GeoCoordinate(47.006, 12.0)
    private val end = GeoCoordinate(47.006, 12.009)
    private val line = stroke(start, bend, end)
    private val pathStart = GeoCoordinate(47.0, 12.0001)
    private val pathBend = GeoCoordinate(47.0059, 12.0001)
    private val pathEnd = GeoCoordinate(47.0059, 12.009)
    private val path = found(pathStart, pathBend, pathEnd)

    private val lake = GeoCoordinate(47.012, 12.018)

    @Test
    fun aWayBackDrawnAnewTakesThePlaceOfTheOneTakenOffBefore() {
        val first = stroke(lake, GeoCoordinate(47.0, 12.018), start)
        val corner = GeoCoordinate(47.012, 12.0)
        val second = stroke(lake, corner, start)
        val foundCorner = GeoCoordinate(47.0119, 12.0001)
        listOf(start, end, lake).forEach(engine::append)
        drawing.hold(first)
        engine.setReturnsToStart(false)

        drawing.hold(second)

        assertLine(start, end, lake, corner, start)
        assertThat(drawing.next).isSameInstanceAs(second)
        val hut = GeoCoordinate(47.012, 12.009)
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(lake, start))
        assertLineIsNear(start, end, lake, hut, corner, start)

        drawing.settle(found(lake, foundCorner, start))
        assertThat(drawing.next).isNull()
        assertThat(engine.isRouting).isFalse()
        assertThat(engine.legs.last().coordinates).contains(foundCorner)
        assertThat(reopened().routeCoordinates).isEqualTo(engine.routeCoordinates)

        // The one taken off stays off, also when nothing of the other is left.
        engine.setReturnsToStart(false)
        engine.removeAt(3)
        engine.setReturnsToStart(true)
        assertThat(engine.routeCoordinates.map { it.coordinate }).doesNotContain(first.coordinates[1])
        assertThat(drawing.next).isNull()
    }

    @Test
    fun aPartOfAWayBackStaysWhenTheRestOfItIsDrawnAnew() {
        val oldBend = GeoCoordinate(47.012, 12.03)
        val hut = GeoCoordinate(47.006, 12.03)
        val old = stroke(lake, oldBend, GeoCoordinate(47.0, 12.03), start)
        val newBend = GeoCoordinate(47.003, 12.02)
        val rest = stroke(hut, newBend, start)
        listOf(start, end, lake).forEach(engine::append)
        drawing.hold(old)
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(lake, start))
        engine.setReturnsToStart(false)

        drawing.hold(rest)

        assertLine(start, end, lake, oldBend, hut, newBend, start)
        drawing.settle(TrailTrace.loose(old))
        assertThat(drawing.next).isSameInstanceAs(rest)
        assertLine(start, end, lake, oldBend, hut, newBend, start)
    }

    @Test
    fun aLegOfTheLineStaysWhenTheWayBackDrawnLaterEndsWhereItBegins() {
        val (hut, corner, newBend) = listOf(
            GeoCoordinate(47.006, 12.0045),
            GeoCoordinate(47.006, 12.009),
            GeoCoordinate(47.003, 12.012)
        )
        drawing.hold(stroke(start, bend, corner, lake))
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(start, lake))
        engine.moveWaypoint(0, 2)

        drawing.hold(stroke(start, newBend, hut))

        assertLineIsNear(hut, corner, lake, start, newBend, hut)
        // The new line runs there now, whichever way round the stops are.
        engine.setReturnsToStart(false)
        engine.moveWaypoint(2, 0)
        assertLineIsNear(start, newBend, hut, corner, lake)
    }

    @Test
    fun aWayBackThatSettledDoesNotComeBackOnceItWasDrawnAnew() {
        val old = GeoCoordinate(47.0, 12.018)
        val hut = GeoCoordinate(47.0, 12.009)
        val second = stroke(lake, GeoCoordinate(47.012, 12.0), start)
        val wayBack = TrailLegEnds(lake, start)
        for (isEdited in listOf(true, false)) {
            engine.clear()
            listOf(start, end, lake).forEach(engine::append)
            drawing.hold(stroke(lake, old, start))
            if (isEdited) engine.addStop(hut, preferredLegEnds = wayBack)
            drawing.settle(found(lake, old, start))
            if (isEdited) engine.removeAt(3)
            assertThat(engine.legs.last().coordinates).contains(old)
            engine.setReturnsToStart(false)

            drawing.hold(second)
            drawing.settle(TrailTrace.loose(second))
            engine.removeAt(3)

            assertThat(engine.legs.last().coordinates).isEqualTo(wayBack.straightCoordinates)
            assertThat(engine.legsAwaitingRoutes(false)).contains(wayBack)
        }
    }

    @Test
    fun aWayBackDrawnAnewIsNotWaitedForAfterItsReplacementSettled() {
        val second = stroke(lake, GeoCoordinate(47.012, 12.0), start)
        listOf(start, end, lake).forEach(engine::append)
        drawing.hold(stroke(lake, GeoCoordinate(47.0, 12.018), start))
        engine.setReturnsToStart(false)
        drawing.hold(second)
        drawing.settle(TrailTrace(listOf(TrailTracePiece(second.coordinates, true))))
        assertThat(drawing.next).isNull()

        engine.setSnapsToPaths(false)
        drawing.hold(stroke(lake, GeoCoordinate(47.018, 12.018), GeoCoordinate(47.018, 12.027)))

        assertThat(drawing.next).isNull()
        assertThat(engine.isRouting).isFalse()
    }

    @Test
    fun aLegTheHikerChoseAnotherWayForTakesNoPartOfTheLine() {
        val near = GeoCoordinate(47.003, 12.0)
        val far = GeoCoordinate(47.006, 12.0045)
        settleWithStops(near, far, TrailTrace.loose(line))
        val all = TrailLegEnds(start, end)
        engine.moveWaypoint(3, 1)
        assertThat(engine.legs.last().coordinates).doesNotContain(bend)
        engine.beginRouting(listOf(all))
        engine.applyRoute(all, TrailLegRoute.straight(all, TrailLegSnap.Snapped))

        assertThat(engine.chooseAlternative(legIndex = 0, alternativeIndex = 0)).isTrue()

        assertLine(start, end, near, bend, far)
        engine.moveWaypoint(1, 3)
        assertLine(start, near, bend, far, end)
        engine.moveWaypoint(3, 1)
        assertLine(start, end, near, bend, far)
    }

    @Test
    fun aLegThatLosesItsPartOfTheLineToAnotherIsTheRoutersAgain() {
        val near = GeoCoordinate(47.003, 12.0)
        val far = GeoCoordinate(47.006, 12.0045)
        settleWithStops(near, far)
        val lost = TrailLegEnds(near, far)
        assertThat(engine.legsAwaitingRoutes(false)).isEmpty()

        engine.moveWaypoint(3, 1)

        assertLine(start, pathStart, pathBend, pathEnd, end, near, far)
        assertThat(engine.legsAwaitingRoutes(false)).containsExactly(TrailLegEnds(end, near), lost).inOrder()
        engine.beginRouting(listOf(lost))
        engine.applyRoute(lost, TrailLegRoute.straight(lost, TrailLegSnap.Snapped))
        assertLine(start, pathStart, pathBend, pathEnd, end, near, far)

        engine.moveWaypoint(1, 3)
        assertThat(engine.legs[1].coordinates).contains(pathBend)
        assertThat(engine.legsAwaitingRoutes(false)).isEmpty()
    }

    @Test
    fun aWayTheHikerChoseForALegOutlivesItsPartOfTheLine() {
        val near = GeoCoordinate(47.003, 12.0)
        val far = GeoCoordinate(47.006, 12.0045)
        settleWithStops(near, far, TrailTrace.loose(line))
        val between = TrailLegEnds(near, far)
        engine.beginRouting(listOf(between))
        engine.applyRoute(between, TrailLegRoute.straight(between, TrailLegSnap.Snapped))
        assertThat(engine.legs[1].coordinates).contains(bend)
        assertThat(engine.chooseAlternative(legIndex = 1, alternativeIndex = 0)).isTrue()
        val chosen = engine.legs[1]

        engine.moveWaypoint(3, 1)
        assertThat(engine.legs.last()).isEqualTo(chosen)
        engine.moveWaypoint(1, 3)
        assertThat(engine.legs[1]).isEqualTo(chosen)

        // The line's own way is the hiker's too, once chosen.
        assertThat(engine.chooseAlternative(legIndex = 1, alternativeIndex = 0)).isTrue()
        engine.moveWaypoint(3, 1)
        assertThat(engine.legs.last().coordinates).contains(bend)
    }

    @Test
    fun aWayChosenBeforeTheTravelModeChangedDoesNotKeepALegOffItsLine() {
        val near = GeoCoordinate(47.003, 12.0)
        val far = GeoCoordinate(47.006, 12.0045)
        val between = TrailLegEnds(near, far)
        val other = TrailLegPath(listOf(near, GeoCoordinate(47.004, 12.004), far), distanceMeters = 500.0)
        drawing.hold(line)
        engine.addStop(far, preferredLegEnds = TrailLegEnds(start, end))
        engine.addStop(near, preferredLegEnds = TrailLegEnds(start, far))
        engine.moveWaypoint(3, 1)
        engine.beginRouting(listOf(between))
        engine.applyRoute(
            between,
            TrailLegRoute.straight(between, TrailLegSnap.Snapped).copy(alternatives = listOf(other))
        )
        assertThat(engine.chooseAlternative(legIndex = 2, alternativeIndex = 0)).isTrue()

        engine.setTravelMode(TrailTravelMode.offered.first { it != engine.travelMode })
        engine.moveWaypoint(1, 3)
        drawing.settle(path)

        assertThat(engine.legs[1].coordinates).contains(pathBend)
    }

    @Test
    fun aStopShortlyAfterTheTurnIsOnTheWayBack() {
        // Nearly eight kilometers out and back, so that a step of the comparison is about forty meters
        // long. Closer to the turn than half of one, the two ways cannot be told apart.
        val turn = GeoCoordinate(47.035, 12.0)
        val back = GeoCoordinate(47.035, 12.0003)
        val home = GeoCoordinate(47.001, 12.0003)
        val drawnBack = GeoCoordinate(47.035, 12.0002)
        val drawnHome = GeoCoordinate(47.001, 12.0002)
        val misplaced = (20..200 step 5).filter { meters ->
            val hut = GeoCoordinate(turn.latitude - meters / RouteGeometry.METERS_PER_DEGREE_LATITUDE, 12.00014)
            engine.clear()
            drawing.refuseHeld(TrailLegOutage.UNAVAILABLE)
            drawing.hold(stroke(start, turn, drawnBack, drawnHome))
            engine.addStop(hut, preferredLegEnds = TrailLegEnds(start, drawnHome))
            assertThat(engine.waypoints[1].coordinate).isEqualTo(hut)
            drawing.settle(found(start, turn, back, home))
            back !in engine.legs.first().coordinates
        }
        assertThat(misplaced).isEmpty()
    }

    /** The line settled along [trace] with these two stops on it. */
    private fun settleWithStops(near: GeoCoordinate, far: GeoCoordinate, trace: TrailTrace = path) {
        drawing.hold(line)
        engine.addStop(far, preferredLegEnds = TrailLegEnds(start, end))
        engine.addStop(near, preferredLegEnds = TrailLegEnds(start, far))
        drawing.settle(trace)
    }

    private fun stroke(vararg points: GeoCoordinate) = TrailStroke(points.toList(), 30.0)

    private fun found(vararg points: GeoCoordinate) = TrailTrace(listOf(TrailTracePiece(points.toList(), true)))

    private fun reopened() = TrailDraftEngine().apply { replace(engine.toStoredDraft()) }

    private fun assertLine(vararg points: GeoCoordinate) {
        assertThat(engine.routeCoordinates.map { it.coordinate }).containsExactlyElementsIn(points).inOrder()
    }

    /** For a line with points worked out on it, which land within half a meter. */
    private fun assertLineIsNear(vararg points: GeoCoordinate) {
        val line = engine.routeCoordinates.map { it.coordinate }
        assertWithMessage("$line").that(line).hasSize(points.size)
        for ((actual, expected) in line.zip(points)) {
            assertWithMessage("$line").that(RouteGeometry.distanceMeters(actual, expected)).isLessThan(0.5)
        }
    }
}
