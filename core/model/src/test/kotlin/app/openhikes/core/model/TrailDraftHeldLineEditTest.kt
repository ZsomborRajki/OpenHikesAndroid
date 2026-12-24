package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * The route edited while a drawn line on it still waits for its paths. The edit stands, and the line
 * keeps its bends: along the paths found for it, or as it was drawn where there are none.
 */
class TrailDraftHeldLineEditTest {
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

    private val beyond = GeoCoordinate(47.012, 12.009)
    private val lake = GeoCoordinate(47.012, 12.018)

    @Test
    fun aLineFollowsItsPathBetweenItsStopsWhenAStopWasAddedAfterIt() {
        drawing.hold(line)
        engine.append(lake)
        val stops = engine.waypoints
        assertLine(start, bend, end, lake)

        drawing.settle(path)

        assertLine(start, pathStart, pathBend, pathEnd, end, lake)
        assertThat(engine.waypoints).isEqualTo(stops)
        assertThat(engine.legs.map { it.snap }).containsExactly(TrailLegSnap.Snapped, TrailLegSnap.Freehand).inOrder()
        assertThat(engine.legsAwaitingRoutes(false)).containsExactly(TrailLegEnds(end, lake))
        assertThat(drawing.next).isNull()
        assertThat(reopened().routeCoordinates).isEqualTo(engine.routeCoordinates)
    }

    @Test
    fun twoLinesKeepTheirBendsWhenAStopWasAddedAfterThem() {
        val second = stroke(end, beyond, lake)
        val last = GeoCoordinate(47.0, 12.018)
        val secondBend = beyond.copy(longitude = 12.0091)
        val secondEnd = lake.copy(latitude = 47.0119)
        drawing.hold(line)
        drawing.hold(second)
        engine.append(last)
        assertLine(start, bend, end, beyond, lake, last)

        drawing.settle(path)
        assertLine(start, pathStart, pathBend, pathEnd, end, beyond, lake, last)
        assertThat(engine.legs.map { it.snap })
            .containsExactly(TrailLegSnap.Snapped, TrailLegSnap.Routing, TrailLegSnap.Freehand)
            .inOrder()
        assertThat(drawing.next).isSameInstanceAs(second)

        drawing.settle(found(end, secondBend, secondEnd))
        assertLine(start, pathStart, pathBend, pathEnd, end, secondBend, secondEnd, lake, last)
        assertThat(drawing.next).isNull()
    }

    @Test
    fun aLineDrawnAfterTheStopStillJoinsItWhenBothAreAnswered() {
        val second = stroke(lake, GeoCoordinate(47.0, 12.018))
        val secondEnd = GeoCoordinate(47.0, 12.0181)
        drawing.hold(line)
        engine.append(lake)
        drawing.hold(second)

        drawing.settle(path)
        assertLine(start, pathStart, pathBend, pathEnd, end, lake, second.coordinates.last())
        drawing.settle(found(lake, secondEnd))

        assertLine(start, pathStart, pathBend, pathEnd, end, lake, secondEnd)
    }

    @Test
    fun aLineWithNoPathStaysAsDrawnAndIsOfferedTheRoutersWay() {
        drawing.hold(line)
        engine.append(lake)

        drawing.settle(TrailTrace.loose(line))

        assertLine(start, bend, end, lake)
        assertThat(engine.isRouting).isFalse()
        val drawn = TrailLegEnds(start, end)
        assertThat(engine.legsAwaitingRoutes(false)).containsExactly(drawn, TrailLegEnds(end, lake)).inOrder()
        engine.beginRouting(listOf(drawn))
        assertLine(start, bend, end, lake)
        engine.applyRoute(drawn, TrailLegRoute.straight(drawn, TrailLegSnap.Snapped))
        assertLine(start, bend, end, lake)
        assertThat(engine.legs.first().alternatives.single().coordinates).containsExactly(start, end).inOrder()
    }

    @Test
    fun aGapBetweenThePathsIsBridgedAndFlagged() {
        val gap = GeoCoordinate(47.003, 12.0001)
        drawing.hold(line)
        engine.append(lake)

        drawing.settle(
            TrailTrace(
                listOf(
                    TrailTracePiece(listOf(pathStart, gap), true),
                    TrailTracePiece(listOf(gap, pathBend), false),
                    TrailTracePiece(listOf(pathBend, pathEnd), true)
                )
            )
        )

        assertLine(start, pathStart, gap, pathBend, pathEnd, end, lake)
        assertThat(engine.chosenLegs.single().hasUncheckedAccess).isTrue()
    }

    @Test
    fun aGapBetweenThePathsKeepsTheBendsItWasDrawnWith() {
        // Two bends less than a finger's width off the straight line, which the matcher leaves out of a gap.
        val left = GeoCoordinate(47.001, 11.9997)
        val right = GeoCoordinate(47.002, 12.0002)
        val rejoined = GeoCoordinate(47.003, 12.0001)
        val bent = stroke(start, left, right, bend, end)
        drawing.hold(bent)
        engine.append(lake)
        val gap = bent.simplify(listOf(start, left, right, rejoined))
        assertThat(gap).containsExactly(start, rejoined).inOrder()

        drawing.settle(
            TrailTrace(
                listOf(TrailTracePiece(gap, false), TrailTracePiece(listOf(rejoined, pathBend, pathEnd), true))
            )
        )

        assertLine(start, left, right, rejoined, pathBend, pathEnd, end, lake)
        assertThat(engine.chosenLegs.single().hasUncheckedAccess).isTrue()
    }

    @Test
    fun aStopPutIntoTheLinePartsItWithoutStraighteningIt() {
        // A little off the line, and off the path.
        val hut = GeoCoordinate(47.003, 11.9999)
        drawing.hold(line)
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(start, end))

        assertLineIsNear(start, GeoCoordinate(47.003, 12.0), hut, GeoCoordinate(47.003, 12.0), bend, end)
        assertThat(engine.legsAwaitingRoutes(false)).isEmpty()
        assertThat(reopened().routeCoordinates).isEqualTo(engine.routeCoordinates)

        drawing.settle(path)

        val passing = GeoCoordinate(47.003, 12.0001)
        assertLineIsNear(start, pathStart, passing, hut, passing, pathBend, pathEnd, end)
        assertThat(engine.coordinates).containsExactly(start, hut, end).inOrder()
        assertThat(engine.legs.map { it.snap }).containsExactly(TrailLegSnap.Snapped, TrailLegSnap.Snapped)
        assertThat(engine.legsAwaitingRoutes(false)).isEmpty()
    }

    @Test
    fun aStopPutIntoALineWithNoPathLeavesItAsDrawn() {
        val hut = GeoCoordinate(47.003, 12.0)
        drawing.hold(line)
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(start, end))

        drawing.settle(TrailTrace.loose(line))

        assertLineIsNear(start, hut, bend, end)
        assertThat(engine.isRouting).isFalse()
    }

    @Test
    fun aStopPutIntoTheWayBackOfALineStaysOnTheWayBack() {
        val turn = GeoCoordinate(47.006, 12.0)
        val home = GeoCoordinate(47.001, 12.0001)
        val outAndBack = stroke(start, turn, home)
        val hut = GeoCoordinate(47.002, 12.0001)
        drawing.hold(outAndBack)
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(start, home))

        // One path both ways, so the hut is as near to it going out as coming back.
        drawing.settle(found(start, turn, home.copy(longitude = 12.0)))

        val passing = hut.copy(longitude = 12.0)
        assertLineIsNear(start, turn, passing, hut, passing, home.copy(longitude = 12.0), home)
    }

    @Test
    fun aStopTakenOutOfTheLineAgainGivesTheLineBack() {
        val hut = GeoCoordinate(47.003, 12.0)
        drawing.hold(line)
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(start, end))
        engine.removeAt(1)

        assertLine(start, bend, end)
        drawing.settle(path)
        assertLine(pathStart, pathBend, pathEnd)

        drawing.hold(stroke(pathEnd, beyond, lake))
        engine.addStop(beyond, preferredLegEnds = TrailLegEnds(pathEnd, lake))
        drawing.settle(found(pathEnd, beyond, lake))
        engine.removeAt(2)
        assertLine(pathStart, pathBend, pathEnd, beyond, lake)
    }

    @Test
    fun aStopTakenOffTheEndAgainLeavesTheLineToSettleAsUsual() {
        drawing.hold(line)
        engine.append(lake)
        engine.removeAt(2)

        drawing.settle(path)

        assertLine(pathStart, pathBend, pathEnd)
        assertThat(engine.coordinates).containsExactly(pathStart, pathEnd).inOrder()
    }

    @Test
    fun aStopAddedAfterALineDrawnToTheOnlyStopStaysLast() {
        engine.append(end)
        drawing.hold(line)
        engine.append(lake)

        drawing.settle(path)

        assertLine(start, pathStart, pathBend, pathEnd, end, lake)
        assertThat(engine.coordinates).containsExactly(start, end, lake).inOrder()
    }

    @Test
    fun aStopAddedAfterAnOpenDestinationStaysAfterIt() {
        engine.fill(TrailStopRole.End, beyond)
        drawing.hold(line)
        engine.append(lake)

        drawing.settle(path)

        assertLine(start, pathStart, pathBend, pathEnd, end, beyond, lake)
        assertThat(engine.coordinates).containsExactly(start, end, beyond, lake).inOrder()
    }

    @Test
    fun aRemovedOrMovedStopIsNotBroughtBackByTheAnswer() {
        val before = GeoCoordinate(46.99, 12.0)
        val elsewhere = GeoCoordinate(47.0, 12.02)
        val besideStart = start.copy(longitude = 11.9994)
        val edits = mapOf<String, Pair<List<GeoCoordinate>, TrailDraftEngine.() -> Unit>>(
            "start removed" to (listOf(before, end) to { removeAt(1) }),
            "start moved" to (listOf(before, elsewhere, end) to { move(1, elsewhere) }),
            "start moved past the line's reach" to (listOf(before, besideStart, end) to { move(1, besideStart) }),
            "end removed" to (listOf(before, start) to { removeAt(2) }),
            "end moved" to (listOf(before, start, elsewhere) to { move(2, elsewhere) }),
            "end put first" to (listOf(end, before, start) to { moveWaypoint(2, 0) }),
            "end removed under a later stop" to (listOf(before, start, lake) to { append(lake).also { removeAt(2) } })
        )
        for ((name, edit) in edits) {
            val (left, change) = edit
            val engine = TrailDraftEngine().apply { listOf(before, start).forEach { append(it) } }
            val drawing = TrailDraftDrawing(engine)
            drawing.hold(line)
            engine.change()
            val stops = engine.waypoints
            drawing.settle(path)

            assertWithMessage(name).that(engine.coordinates).containsExactlyElementsIn(left).inOrder()
            assertWithMessage(name).that(engine.waypoints).isEqualTo(stops)
            assertWithMessage(name).that(engine.isRouting).isFalse()
            assertWithMessage(name).that(engine.chosenLegs).isEmpty()
        }
    }

    @Test
    fun aStopPutBeforeTheLineStaysThereThoughTheLineEndsBesideIt() {
        val besideEnd = end.copy(longitude = 12.0091)
        drawing.hold(line)
        engine.append(besideEnd)
        engine.moveWaypoint(2, 0)

        drawing.settle(path)

        assertLine(besideEnd, start, pathStart, pathBend, pathEnd, end)
        assertThat(engine.coordinates).containsExactly(besideEnd, start, end).inOrder()
    }

    @Test
    fun aStartMovedLessThanAFingersWidthKeepsTheLine() {
        val nudged = start.copy(longitude = 12.0002)
        engine.append(start)
        drawing.hold(line)
        engine.move(0, nudged)

        drawing.settle(path)

        assertLine(nudged, pathStart, pathBend, pathEnd)
        assertThat(engine.coordinates).containsExactly(nudged, pathEnd).inOrder()
    }

    @Test
    fun aStopAddedToALoopTheLineClosedLeavesTheRestOfTheLine() {
        val loop = stroke(start, bend, end, GeoCoordinate(47.0, 12.009), start)
        drawing.hold(loop)
        assertThat(engine.returnsToStart).isTrue()
        val drawn = engine.legs.dropLast(1)
        engine.append(lake)
        val stops = engine.waypoints

        drawing.settle(found(*loop.coordinates.toTypedArray()))

        assertThat(engine.waypoints).isEqualTo(stops)
        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.legs.take(2).map { it.coordinates }).isEqualTo(drawn.map { it.coordinates })
        assertThat(engine.legs.map { it.snap }.take(2)).containsExactly(TrailLegSnap.Snapped, TrailLegSnap.Snapped)
        assertThat(engine.legsAwaitingRoutes(false)).hasSize(2)

        // Without the added stop, the line is the whole loop again.
        engine.removeAt(3)
        assertThat(engine.distanceMeters).isWithin(1.0).of(loop.lengthMeters)
    }

    @Test
    fun aStopAddedToALoopDoesNotHaveItsDrawnWayBackLaidTwice() {
        for (stop in listOf(start, bend, end)) engine.append(stop)
        drawing.hold(stroke(end, GeoCoordinate(47.0, 12.009), start))
        assertThat(engine.returnsToStart).isTrue()
        engine.append(lake)

        drawing.settle(found(end, GeoCoordinate(47.0, 12.009), start))

        assertThat(engine.coordinates).containsExactly(start, bend, end, lake).inOrder()
        assertThat(engine.returnsToStart).isTrue()
    }

    @Test
    fun aLoopTheHikerClosedOrChangedStaysClosedWhenAnEarlierLineSettles() {
        engine.append(start)
        engine.append(bend)
        val first = stroke(bend, end)
        val back = stroke(end, GeoCoordinate(47.0, 12.009), start)
        drawing.hold(first)
        drawing.hold(back)
        val moved = GeoCoordinate(46.99, 12.0)
        engine.move(0, moved)

        drawing.settle(found(bend, end))
        drawing.settle(found(*back.coordinates.toTypedArray()))

        assertThat(engine.coordinates).containsExactly(moved, bend, end).inOrder()
        assertThat(engine.returnsToStart).isTrue()
    }

    @Test
    fun aLoopTheHikerOpenedIsNotClosedAgainByALineDrawnOnIt() {
        for (stop in listOf(start, bend, end)) engine.append(stop)
        engine.setReturnsToStart(true)
        val home = GeoCoordinate(47.0, 12.0002)
        val corner = GeoCoordinate(47.0, 12.009)
        drawing.hold(stroke(end, corner, home))
        engine.setReturnsToStart(false)

        drawing.settle(found(end, corner, home))

        assertThat(engine.returnsToStart).isFalse()
        assertLine(start, bend, end, corner, home)
    }

    @Test
    fun aLineKeepsItsBendsWhenTheHikerClosesTheLoopAfterIt() {
        engine.append(GeoCoordinate(46.995, 12.005))
        engine.append(start)
        drawing.hold(line)
        engine.setReturnsToStart(true)

        drawing.settle(path)

        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.legs[1].coordinates).containsExactly(start, pathStart, pathBend, pathEnd).inOrder()
        assertThat(engine.coordinates).hasSize(3)
    }

    @Test
    fun withoutFollowPathsTheBendsBecomeStopsBeforeTheStopAddedAfterThem() {
        val hut = GeoCoordinate(47.003, 12.0)
        drawing.hold(line)
        engine.append(lake)
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(start, end))
        engine.setSnapsToPaths(false)
        assertLineIsNear(start, hut, bend, end, lake)

        drawing.settleWithoutPaths()

        assertThat(engine.coordinates).containsExactly(start, hut, bend, end, lake).inOrder()
        assertLine(start, hut, bend, end, lake)
        assertThat(engine.isRouting).isFalse()
        assertThat(drawing.next).isNull()
    }

    @Test
    fun aRefusedLineKeepsItsBendsWithStopsInItAndAfterIt() {
        val hut = GeoCoordinate(47.003, 12.0)
        drawing.hold(line)
        drawing.hold(stroke(end, beyond, lake))
        engine.addStop(hut, preferredLegEnds = TrailLegEnds(start, end))
        engine.append(GeoCoordinate(47.0, 12.018))

        drawing.refuseHeld(TrailLegOutage.UNAVAILABLE)

        val drawn = listOf(start, hut, bend, end, beyond, lake, GeoCoordinate(47.0, 12.018)).toTypedArray()
        assertLineIsNear(*drawn)
        assertThat(engine.legs.count { it.snap.isRetryable }).isEqualTo(3)
        engine.removeAt(1)
        assertLine(start, bend, end, beyond, lake, GeoCoordinate(47.0, 12.018))
    }

    @Test
    fun aTravelModeChangedMeanwhileLeavesTheLineWaitingForItsOwnAnswer() {
        drawing.hold(line)
        engine.append(lake)
        engine.setTravelMode(TrailTravelMode.WALKING)
        engine.stopRouting()
        assertLine(start, bend, end, lake)
        assertThat(drawing.next).isSameInstanceAs(line)

        drawing.settle(path)

        assertLine(start, pathStart, pathBend, pathEnd, end, lake)
    }

    @Test
    fun aLongLineFollowsItsPathThroughTheStopsItWasDividedAt() {
        val far = GeoCoordinate(47.1, 12.0)
        val corner = GeoCoordinate(47.1, 12.02)
        val long = TrailStroke(listOf(start, far, corner), 200.0)
        drawing.hold(long)
        engine.append(lake)
        val stops = engine.coordinates
        assertThat(stops).hasSize(4)

        val pathFar = GeoCoordinate(47.1, 12.0002)
        drawing.settle(found(pathStart, pathFar, corner))

        assertThat(engine.coordinates).isEqualTo(stops)
        val middle = stops[1]
        val onPath = GeoCoordinate(middle.latitude, 12.0001 + (middle.latitude - 47.0) * 0.001)
        assertLineIsNear(start, pathStart, onPath, middle, onPath, pathFar, corner, lake)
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
