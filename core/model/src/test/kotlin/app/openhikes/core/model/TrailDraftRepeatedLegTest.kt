package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

class TrailDraftRepeatedLegTest {
    private val a = GeoCoordinate(47.7180, 12.8300)
    private val c = GeoCoordinate(47.7200, 12.8320)
    private val ends = TrailLegEnds(a, c)
    private val main = listOf(a, c)
    private val east = listOf(a, GeoCoordinate(47.7190, 12.8325), c)
    private val west = listOf(a, GeoCoordinate(47.7190, 12.8295), c)
    private val route = TrailLegRoute.straight(ends, TrailLegSnap.Snapped).copy(
        alternatives = listOf(east, west).map { TrailLegPath(it, RouteGeometry.lengthMeters(it)) }
    )

    @Test
    fun firstChoiceLeavesLaterVisitOnMainPathAcrossRebuildRestoreAndReroute() {
        val engine = repeated()
        assertThat(engine.chooseAlternative(0, 0)).isTrue()
        val distance = engine.legs.sumOf { it.distanceMeters }
        engine.placeAt(1, c, "Hut")
        engine.assertWays(east, main)
        engine.reroute()
        engine.assertWays(east, main)

        val restored = reopen(engine.toStoredDraft())
        restored.assertWays(east, main)
        assertThat(restored.legs.sumOf { it.distanceMeters }).isEqualTo(distance)
    }

    @Test
    fun differentChoicesStayWithTheirArrivalStopsWhenLegNumbersChange() {
        val engine = repeated()
        assertThat(engine.chooseAlternative(0, 0)).isTrue()
        assertThat(engine.chooseAlternative(2, 1)).isTrue()
        engine.insert(GeoCoordinate(47.7205, 12.8310), intoLegAt = 1)
        engine.assertWays(east, west)
        val restored = reopen(engine.toStoredDraft())
        restored.assertWays(east, west)
        restored.removeAt(0)
        restored.append(a)
        restored.append(c)
        restored.assertWays(west, main)
        restored.reroute()
        restored.assertWays(west, main)
    }

    @Test
    fun drawingAnotherVisitKeepsTheEarlierChoiceWhileWaitingAndOnceMatched() {
        val engine = repeated()
        engine.removeAt(3)
        assertThat(engine.chooseAlternative(0, 0)).isTrue()
        val drawing = TrailDraftDrawing(engine)
        drawing.hold(TrailStroke(west, 30.0))
        reopen(engine.toStoredDraft()).assertWays(east, west)
        drawing.settle(TrailTrace(listOf(TrailTracePiece(west, true))))
        engine.assertWays(east, west)
        reopen(engine.toStoredDraft()).assertWays(east, west)
    }

    @Test
    fun loopReturnHasItsOwnChoice() {
        val engine = TrailDraftEngine().apply {
            listOf(c, a, c, a).forEach { append(it) }
            setReturnsToStart(true)
            reroute()
        }
        assertThat(engine.chooseAlternative(3, 1)).isTrue()
        reopen(engine.toStoredDraft()).assertWays(main, west)
    }

    @Test
    fun oldEndpointChoicesOpenAsBeforeAndCanThenBeChangedIndependently() {
        val old = TrailLegChoice(a, c, east, RouteGeometry.lengthMeters(east))
        val draft = repeated().toStoredDraft().copy(chosenLegs = listOf(old, old))
        assertThat(Json.encodeToString(draft)).doesNotContain("arrivingAtId")
        val restored = reopen(draft)
        restored.assertWays(east, east)
        assertThat(restored.chooseAlternative(2, 1)).isTrue()
        reopen(restored.toStoredDraft()).assertWays(east, west)
    }

    private fun repeated() = TrailDraftEngine().apply {
        listOf(a, c, a, c).forEach { append(it) }
        reroute()
    }

    private fun reopen(draft: StoredTrailDraft) = TrailDraftEngine().apply {
        replace(Json.decodeFromString<StoredTrailDraft>(Json.encodeToString(draft)))
        reroute()
    }

    private fun TrailDraftEngine.reroute() {
        beginRouting(listOf(ends))
        applyRoute(ends, route)
    }

    private fun TrailDraftEngine.assertWays(first: List<GeoCoordinate>, second: List<GeoCoordinate>) {
        assertThat(legs.filter { it.ends == ends }.map { it.coordinates }).containsExactly(first, second).inOrder()
    }
}
