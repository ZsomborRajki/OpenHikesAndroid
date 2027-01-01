package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A way back drawn with a finger on a route that is a loop already: it stands over the one the loop had. */
class TrailDraftLoopWayBackTest {
    private val engine = TrailDraftEngine()
    private val drawing = TrailDraftDrawing(engine)
    private val start = GeoCoordinate(47.0, 12.0)
    private val bend = GeoCoordinate(47.006, 12.0)
    private val end = GeoCoordinate(47.006, 12.009)
    private val pathEnd = GeoCoordinate(47.0059, 12.009)

    @Test
    fun aLineFromALoopsLastStopToItsStartIsItsWayBack() {
        closeALoop()
        val stops = engine.waypoints
        val corner = GeoCoordinate(47.0, 12.009)
        val back = TrailStroke(listOf(end, corner, GeoCoordinate(47.0, 12.0001)), 30.0)

        drawing.hold(back)

        assertThat(engine.waypoints).isEqualTo(stops)
        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.returnLeg?.snap).isEqualTo(TrailLegSnap.Routing)
        assertThat(engine.returnLeg?.coordinates).isEqualTo(back.coordinates + start)

        val path = listOf(end, GeoCoordinate(47.0001, 12.009), GeoCoordinate(47.0001, 12.0001))
        drawing.settle(TrailTrace(listOf(TrailTracePiece(path, true))))

        assertThat(engine.waypoints).isEqualTo(stops)
        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.returnLeg?.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(engine.returnLeg?.coordinates).isEqualTo(path + start)
        assertThat(drawing.next).isNull()
    }

    @Test
    fun aWayBackDrawnOnALoopIsRestoredWhileItWaitsAndOnceItHasItsPaths() {
        closeALoop()
        val back = TrailStroke(listOf(end, GeoCoordinate(47.0, 12.009), start), 30.0)
        drawing.hold(back)
        assertRestoredWithWayBack(back)

        drawing.settle(TrailTrace(listOf(TrailTracePiece(back.coordinates, true))))

        assertRestoredWithWayBack(back)
    }

    @Test
    fun aWayBackDrawnTooFarOutToFollowPathsTakesThePlaceOfTheOneThereWas() {
        closeALoop()
        val home = TrailLegEnds(end, start)
        val around = listOf(end, GeoCoordinate(47.0, 12.009), start)
        engine.beginRouting(listOf(home))
        engine.applyRoute(home, TrailLegRoute(around, RouteGeometry.lengthMeters(around), TrailLegSnap.Snapped))

        drawing.hold(TrailStroke(listOf(end, start), 500.0))

        assertThat(engine.waypoints).hasSize(3)
        assertThat(engine.returnLeg?.coordinates).containsExactly(end, start).inOrder()
        assertThat(engine.legsAwaitingRoutes(false)).contains(home)
    }

    @Test
    fun otherLinesDrawnOnALoopAddTheirStopsBeforeItsWayBack() {
        val nearStart = GeoCoordinate(47.0, 12.0001)
        val away = GeoCoordinate(46.99, 12.0)
        val added = mapOf(
            // From another stop to the start, out from the start, and from the last stop past the start.
            TrailStroke(listOf(bend, nearStart), 30.0) to listOf(bend, nearStart),
            TrailStroke(listOf(start, away), 30.0) to listOf(start, away),
            TrailStroke(listOf(end, nearStart, away), 30.0) to listOf(away)
        )
        for ((line, stops) in added) {
            engine.clear()
            closeALoop()
            drawing.hold(line)
            drawing.settle(TrailTrace(listOf(TrailTracePiece(line.coordinates, true))))
            assertThat(engine.coordinates).isEqualTo(listOf(start, bend, end) + stops)
            assertThat(engine.returnsToStart).isTrue()
        }
    }

    @Test
    fun aWayBackTakenUpAgainLeavesTheLoopWithTheWayItHad() {
        for (isChosen in listOf(true, false)) {
            val engine = loopWithTwoWaysHome()
            if (isChosen) engine.chooseAlternative(legIndex = 2, alternativeIndex = 0)
            val stops = engine.waypoints
            val legs = engine.legs
            val chosen = engine.chosenLegs
            val line = stroke(end, GeoCoordinate(47.003, 12.009), start)
            val drawn = TrailTrace(listOf(TrailTracePiece(line.coordinates, true)))
            val addition = TrailTracePlan(engine, line, drawn).plan(emptyList())
            engine.addTrace(addition, waiting = true)
            assertThat(engine.returnLeg?.coordinates).isEqualTo(line.coordinates)

            assertThat(engine.liftTrace(addition)).isEmpty()

            assertThat(engine.waypoints).isEqualTo(stops)
            assertThat(engine.returnsToStart).isTrue()
            assertThat(engine.legs).isEqualTo(legs)
            assertThat(engine.chosenLegs).isEqualTo(chosen)
        }
    }

    @Test
    fun aWayHomeChosenForOneTravelModeIsNotGivenBackInAnother() {
        val engine = loopWithTwoWaysHome()
        engine.chooseAlternative(legIndex = 2, alternativeIndex = 0)
        val line = stroke(end, GeoCoordinate(47.003, 12.009), start)
        val addition = TrailTracePlan(engine, line, TrailTrace.loose(line)).plan(emptyList())
        engine.addTrace(addition, waiting = true)
        engine.setTravelMode(TrailTravelMode.WALKING)

        engine.liftTrace(addition)

        assertThat(engine.chosenLegs).isEmpty()
        assertThat(engine.returnLeg?.coordinates).containsExactly(end, start).inOrder()
    }

    @Test
    fun aLateAnswerOfTheRouterIsNotDrawnOverAWayBackDrawnSince() {
        closeALoop()
        val home = TrailLegEnds(end, start)
        engine.beginRouting(listOf(home))
        assertThat(engine.awaitsRouter(home)).isTrue()
        val back = stroke(end, GeoCoordinate(47.0, 12.009), start)
        drawing.hold(back)
        assertThat(engine.awaitsRouter(home)).isFalse()

        engine.applyRoute(home, TrailLegRoute.straight(home, TrailLegSnap.Snapped))
        engine.abandonRouting(home)
        assertThat(engine.returnLeg?.coordinates).isEqualTo(back.coordinates)
        assertThat(engine.returnLeg?.snap).isEqualTo(TrailLegSnap.Routing)

        drawing.settle(found(*back.coordinates.toTypedArray()))
        engine.applyRoute(home, TrailLegRoute.straight(home, TrailLegSnap.Snapped))
        assertThat(engine.returnLeg?.coordinates).isEqualTo(back.coordinates)
        assertThat(engine.legsAwaitingRoutes(false)).doesNotContain(home)
    }

    @Test
    fun aWayBackDrawnOnALoopWhileTheLineBeforeItWaitsStaysTheWayBack() {
        // Without the first line the route is too short for a loop while that line is laid down again.
        engine.append(start)
        drawing.hold(stroke(bend, end))
        engine.setReturnsToStart(true)
        val corner = GeoCoordinate(47.0, 12.009)
        drawing.hold(stroke(end, corner, start))
        assertThat(engine.coordinates).containsExactly(start, bend, end).inOrder()

        drawing.settle(found(bend, pathEnd))

        assertThat(engine.coordinates).containsExactly(start, bend, pathEnd).inOrder()
        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.returnLeg?.snap).isEqualTo(TrailLegSnap.Routing)

        drawing.settle(found(end, corner, start))

        assertThat(engine.coordinates).containsExactly(start, bend, pathEnd).inOrder()
        assertThat(engine.returnLeg?.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(engine.returnLeg?.coordinates).contains(corner)
    }

    @Test
    fun ofTwoWaysBackDrawnOnALoopTheLaterOneIsKept() {
        closeALoop()
        val second = stroke(end, GeoCoordinate(47.0, 12.009), start)
        drawing.hold(stroke(end, GeoCoordinate(47.003, 12.012), start))
        drawing.hold(second)
        assertThat(drawing.next).isSameInstanceAs(second)

        drawing.settle(found(*second.coordinates.toTypedArray()))

        assertThat(engine.coordinates).containsExactly(start, bend, end).inOrder()
        assertThat(engine.returnLeg?.coordinates).isEqualTo(second.coordinates)
        assertThat(engine.isRouting).isFalse()
    }

    @Test
    fun aWayBackOfALoopWithoutPathsKeepsItsBendAndTheLoop() {
        closeALoop()
        val corner = GeoCoordinate(47.0, 12.009)
        drawing.hold(stroke(end, corner, GeoCoordinate(47.0, 12.0001)))
        engine.setSnapsToPaths(false)

        drawing.settleWithoutPaths()

        assertThat(engine.coordinates).containsExactly(start, bend, end, corner).inOrder()
        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.isRouting).isFalse()
    }

    private fun closeALoop() {
        for (stop in listOf(start, bend, end)) engine.append(stop)
        engine.setReturnsToStart(true)
    }

    private fun assertRestoredWithWayBack(back: TrailStroke) {
        val restored = TrailDraftEngine().apply { replace(engine.toStoredDraft()) }
        assertThat(restored.waypoints).isEqualTo(engine.waypoints)
        assertThat(restored.returnsToStart).isTrue()
        assertThat(restored.returnLeg?.coordinates).isEqualTo(back.coordinates)
    }

    /** Its way back follows one path, and another by way of a corner is offered beside it. */
    private fun loopWithTwoWaysHome() = TrailDraftEngine().apply {
        for (stop in listOf(start, bend, end)) append(stop)
        setReturnsToStart(true)
        val asked = legs.map { it.ends }
        beginRouting(asked)
        val around = TrailLegPath(listOf(end, GeoCoordinate(47.0, 12.009), start), distanceMeters = 1_350.0)
        for (ends in asked) {
            val others = if (ends.start == end) listOf(around) else emptyList()
            applyRoute(ends, TrailLegRoute.straight(ends, TrailLegSnap.Snapped).copy(alternatives = others))
        }
    }

    private fun stroke(vararg points: GeoCoordinate) = TrailStroke(points.toList(), 30.0)

    private fun found(vararg points: GeoCoordinate) = TrailTrace(listOf(TrailTracePiece(points.toList(), true)))
}
