package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailDraftRedrawTest {
    private val engine = TrailDraftEngine()
    private val drawing = TrailDraftDrawing(engine)
    private val a = GeoCoordinate(47.0, 12.0)
    private val b = GeoCoordinate(47.003, 12.0)
    private val c = GeoCoordinate(47.006, 12.005)
    private val d = GeoCoordinate(47.006, 12.010)
    private val bend = GeoCoordinate(47.006, 12.0)
    private val replacement = GeoCoordinate(47.003, 12.005)

    @Test
    fun redrawingAnInnerLegKeepsTheLongerLegWithoutRevivingTheInnerOne() {
        val line = holdAndSplit()
        drawing.settle(found(line))
        engine.moveWaypoint(2, 0)
        engine.moveWaypoint(3, 2)
        assertThat(engine.coordinates).containsExactly(c, a, d, b).inOrder()

        drawAndMatch(b, replacement, c)
        assertThat(engine.legs[1].coordinates).contains(bend)
        assertThat(engine.legs.last().coordinates).contains(replacement)
        engine.moveWaypoint(2, 1)
        assertThat(engine.legs.last().coordinates).contains(replacement)
        assertThat(engine.legs.last().coordinates).doesNotContain(bend)
    }

    @Test
    fun aLongerRedrawTakesTheRestOfAPartlyReplacedLine() {
        listOf(a, b, c).forEach(engine::append)
        val corner = GeoCoordinate(47.009, 12.010)
        val line = stroke(c, corner, d, a)
        drawing.hold(line)
        engine.insert(d, intoLegAt = 2)
        drawing.settle(found(line))
        assertThat(engine.legs[2].coordinates).contains(corner)
        engine.setReturnsToStart(false)
        drawAndMatch(d, replacement, a)
        engine.setReturnsToStart(false)
        engine.moveWaypoint(3, 2)
        drawAndMatch(c, replacement, a)
        engine.moveWaypoint(2, 3)

        assertThat(engine.legs[2].coordinates).doesNotContain(corner)
        assertThat(engine.legsAwaitingRoutes(false)).contains(TrailLegEnds(c, d))
    }

    @Test
    fun changingTravelModeImmediatelyReturnsTheChosenLegToTheWaitingLine() {
        holdAndSplit()
        engine.moveWaypoint(3, 1)
        val between = TrailLegEnds(b, c)
        val other = TrailLegPath(listOf(b, replacement, c), distanceMeters = 500.0)
        engine.beginRouting(listOf(between))
        engine.applyRoute(
            between,
            TrailLegRoute.straight(between, TrailLegSnap.Snapped).copy(alternatives = listOf(other))
        )
        assertThat(engine.chooseAlternative(legIndex = 2, alternativeIndex = 0)).isTrue()
        engine.removeAt(0)
        assertThat(engine.legs.last().coordinates).contains(replacement)

        engine.setTravelMode(TrailTravelMode.WALKING)

        assertThat(engine.legs.last().coordinates).contains(bend)
        assertThat(engine.legs.last().snap).isEqualTo(TrailLegSnap.Routing)
    }

    @Test
    fun aStopOnTheShortClosingConnectorKeepsTheLongWayAround() {
        val nearStart = GeoCoordinate(47.0, 12.0002)
        val line = stroke(a, bend, d, nearStart)
        drawing.hold(line)
        assertThat(engine.returnsToStart).isTrue()
        val onConnector = GeoCoordinate(47.0, 12.0001)
        engine.insert(onConnector, intoLegAt = engine.legs.lastIndex)
        drawing.settle(found(line))
        while (engine.waypoints.size > 2) engine.removeAt(1)

        assertThat(engine.coordinates).containsExactly(a, onConnector).inOrder()
        assertThat(engine.legs.single().coordinates).contains(bend)
        assertThat(engine.legs.single().coordinates).contains(d)
    }

    private fun holdAndSplit(): TrailStroke {
        val line = stroke(a, bend, d)
        drawing.hold(line)
        engine.insert(b, intoLegAt = 0)
        engine.insert(c, intoLegAt = 1)
        return line
    }

    private fun drawAndMatch(vararg points: GeoCoordinate) {
        val line = stroke(*points)
        drawing.hold(line)
        drawing.settle(found(line))
    }

    private fun stroke(vararg points: GeoCoordinate) = TrailStroke(points.toList(), 30.0)

    private fun found(line: TrailStroke) = TrailTrace(listOf(TrailTracePiece(line.coordinates, true)))
}
