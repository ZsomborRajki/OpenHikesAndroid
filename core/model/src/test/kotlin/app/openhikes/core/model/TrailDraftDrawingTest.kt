package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailDraftDrawingTest {
    private val engine = TrailDraftEngine()
    private val drawing = TrailDraftDrawing(engine)
    private val start = GeoCoordinate(47.0, 12.0)
    private val bend = GeoCoordinate(47.006, 12.0)
    private val end = GeoCoordinate(47.006, 12.009)
    private val stroke = TrailStroke(listOf(start, bend, end), 30.0)
    private val matched = TrailTrace(listOf(TrailTracePiece(stroke.coordinates, true)))

    private fun place(name: String, meters: Double, off: Double = 0.0) = TrailPlaceRow(
        TrailPoint(name, HikeId("none"), bend, name = name),
        TrailPlaceAnchor(meters, off)
    )

    @Test
    fun heldLineIsKeptImmediatelyThenSplitAtSpacedNamedPlacesWithoutShortcutting() {
        drawing.hold(stroke)
        val ids = engine.waypoints.map { it.id }
        assertThat(engine.isRouting).isTrue()
        assertThat(engine.toStoredDraft().chosenLegs.single().coordinates).isEqualTo(stroke.coordinates)
        drawing.settle(
            matched.copy(
                places = listOf(
                    place("Spring", 990.0),
                    place("Pass", 360.0),
                    place("Hut", 140.0),
                    place("Seat", 380.0),
                    place("Pass", 640.0),
                    place("", 720.0),
                    place("Lake", 810.0, 90.0)
                )
            )
        )
        assertThat(engine.waypoints.map { it.name }).containsExactly("", "Pass", "Spring", "").inOrder()
        assertThat(engine.waypoints.map { it.id }).containsAtLeastElementsIn(ids).inOrder()
        assertThat(engine.routeCoordinates.map { it.coordinate }).contains(bend)
        assertThat(engine.legsAwaitingRoutes(false)).isEmpty()
        assertThat(engine.distanceMeters).isWithin(0.01).of(stroke.lengthMeters)
        assertThat(engine.chosenLegs).hasSize(3)
    }

    @Test
    fun restoreKeepsTheDrawnWayEvenWhenTheGraphIsOffline() {
        drawing.hold(stroke)
        drawing.settle(matched)
        val restored = TrailDraftEngine().apply { replace(engine.toStoredDraft()) }
        val ends = restored.legs.single().ends
        assertThat(restored.legs.single().coordinates).isEqualTo(stroke.coordinates)
        restored.beginRouting(listOf(ends))
        restored.applyRoute(ends, TrailLegRoute.straight(ends, TrailLegSnap.Refused(TrailLegOutage.OFFLINE)))
        assertThat(restored.legs.single().coordinates).isEqualTo(stroke.coordinates)
        assertThat(restored.isRouting).isFalse()
    }

    @Test
    fun theSecondStrokeStartsAtTheFirstStrokesSettledEnd() {
        val snapped = end.copy(latitude = 47.0061)
        val next = TrailStroke(listOf(end, end.copy(longitude = 12.02)), 30.0)
        drawing.hold(stroke)
        drawing.hold(next)
        drawing.settle(TrailTrace(listOf(TrailTracePiece(listOf(start, bend, snapped), true))))
        assertThat(engine.coordinates).containsExactly(start, snapped, next.coordinates.last()).inOrder()
        assertThat(engine.legs.last().snap).isEqualTo(TrailLegSnap.Routing)
        drawing.settle(TrailTrace(listOf(TrailTracePiece(next.coordinates, true))))
        assertThat(engine.legs.last().coordinates.first()).isEqualTo(snapped)
        assertThat(engine.chosenLegs).hasSize(2)
    }

    @Test
    fun aMovedStopIsNeverPutBackByALateAnswer() {
        drawing.hold(stroke)
        engine.move(1, bend)
        drawing.settle(matched)
        assertThat(engine.coordinates).containsExactly(start, bend).inOrder()
        assertThat(engine.legsAwaitingRoutes(false)).hasSize(1)
        assertThat(engine.chosenLegs).isEmpty()
    }

    @Test
    fun anOpenStartAndAClosedLoopReuseThePinAtTheJoin() {
        engine.fill(TrailStopRole.End, end, "Lake")
        drawing.hold(stroke)
        drawing.settle(matched)
        assertThat(engine.coordinates).containsExactly(start, end).inOrder()
        assertThat(engine.waypoints.last().name).isEqualTo("Lake")
        val back = TrailStroke(listOf(end, start), 30.0)
        drawing.hold(back)
        drawing.settle(TrailTrace(listOf(TrailTracePiece(back.coordinates, true))))
        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.coordinates).hasSize(3)
        assertThat(engine.returnLeg?.coordinates?.last()).isEqualTo(start)
    }

    @Test
    fun aLoopOnAnEmptyMapNeedsNoSecondStartPin() {
        val loop = TrailStroke(stroke.coordinates + start, 25.0)
        drawing.hold(loop)
        drawing.settle(TrailTrace(listOf(TrailTracePiece(loop.coordinates, true))))
        assertThat(engine.coordinates).hasSize(3)
        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.chosenLegs).hasSize(3)
        assertThat(engine.distanceMeters).isWithin(1.0).of(loop.lengthMeters)
    }

    @Test
    fun anUnmappedStrokeClosesEvenIfSimplifyingItLeavesOnlyOneBend() {
        engine.setSnapsToPaths(false)
        val almostStart = start.copy(longitude = 12.0002)
        val loop = TrailStroke(listOf(start, bend, almostStart), 25.0)

        drawing.hold(loop)

        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.coordinates).hasSize(3)
        assertThat(engine.coordinates).doesNotContain(almostStart)
        assertThat(engine.returnLeg?.coordinates?.last()).isEqualTo(start)
        assertThat(engine.chosenLegs).isEmpty()
    }

    @Test
    fun longWaysAreSplitAndFarConnectorsAreFlagged() {
        val far = start.copy(latitude = 47.16)
        val long = TrailStroke(listOf(start, far), 200.0)
        engine.append(start.copy(latitude = 46.9985))
        drawing.hold(long)
        drawing.settle(TrailTrace(listOf(TrailTracePiece(long.coordinates, true))))
        assertThat(engine.chosenLegs).hasSize(3)
        assertThat(engine.chosenLegs.first().hasUncheckedAccess).isTrue()
        assertThat(engine.chosenLegs.all { it.distanceMeters < 8_000 }).isTrue()
    }

    @Test
    fun aRefusedHeldLineKeepsItsBendsBesideALaterStopAndWhenAskedForAgain() {
        drawing.hold(stroke)
        engine.append(end.copy(longitude = 12.02))
        drawing.refuseHeld(TrailLegOutage.UNAVAILABLE)

        val drawn = engine.legs.first()
        assertThat(drawn.coordinates).isEqualTo(stroke.coordinates)
        assertThat(drawn.snap).isEqualTo(TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE))
        assertThat(drawing.next).isNull()
        assertThat(engine.legsAwaitingRoutes(retryingRefusals = true)).contains(drawn.ends)

        engine.beginRouting(listOf(drawn.ends))
        engine.applyRoute(drawn.ends, TrailLegRoute.straight(drawn.ends, TrailLegSnap.Snapped))
        assertThat(engine.legs.first().coordinates).isEqualTo(stroke.coordinates)
        assertThat(engine.legs.first().alternatives.single().coordinates).containsExactly(start, end).inOrder()
        assertThat(engine.toStoredDraft().chosenLegs.single().coordinates).isEqualTo(stroke.coordinates)
    }
}
