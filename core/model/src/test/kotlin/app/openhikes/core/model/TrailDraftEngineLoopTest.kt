package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * A route that goes back to where it began: [TrailDraftEngine.returnsToStart]. One leg more and no
 * point more, a loop that stays closed while it is added to, and a start that ends two legs.
 */
class TrailDraftEngineLoopTest {
    private val south = GeoCoordinate(47.7180, 12.8300)
    private val aside = GeoCoordinate(47.7200, 12.8350)
    private val north = GeoCoordinate(47.7220, 12.8300)
    private val besideTheStart = GeoCoordinate(47.7185, 12.8300)
    private val far = GeoCoordinate(47.7300, 12.8300)

    /** Three points not on one line, so the way back covers ground the way out did not. */
    private fun triangle(): TrailDraftEngine = TrailDraftEngine().apply {
        append(south)
        append(aside)
        append(north)
    }

    @Test
    fun twoPointsMakeAWayOutThatCannotReturn() {
        val engine = TrailDraftEngine()
        engine.append(south)
        engine.append(north)
        assertThat(engine.offersReturnToStart).isFalse()

        assertThat(engine.setReturnsToStart(true)).isFalse()

        assertThat(engine.returnsToStart).isFalse()
        assertThat(engine.legs).hasSize(1)
    }

    @Test
    fun closingAddsOneLegFromTheLastPointToTheFirstAndNoPoint() {
        val engine = triangle()
        val open = engine.distanceMeters
        assertThat(engine.offersReturnToStart).isTrue()

        assertThat(engine.setReturnsToStart(true)).isTrue()

        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.offersReturnToStart).isFalse()
        assertThat(engine.waypoints).hasSize(3)
        assertThat(engine.legs).hasSize(3)
        val back = requireNotNull(engine.returnLeg)
        assertThat(back.ends).isEqualTo(TrailLegEnds.between(engine.waypoints[2], engine.waypoints[0]))
        assertThat(back.id).isEqualTo(engine.waypoints[0].id)
        assertThat(engine.distanceMeters).isWithin(0.001).of(open + back.distanceMeters)
        // The route a save writes ends where it began, and every stop sits where it sat.
        assertThat(engine.routeCoordinates.first()).isEqualTo(engine.routeCoordinates.last())
        assertThat(engine.distanceAlongLineToWaypointAt(2)).isWithin(0.001).of(open)
        // The last point is a stop on the way round, not where the route ends.
        assertThat(engine.roleOfWaypointAt(2)).isEqualTo(TrailStopRole.Stop(2))
        assertThat(engine.roleOfWaypointAt(0)).isEqualTo(TrailStopRole.Start)
    }

    @Test
    fun openingTheLoopTakesTheWayBackAwayAgain() {
        val engine = triangle()
        val open = engine.distanceMeters
        engine.setReturnsToStart(true)

        assertThat(engine.setReturnsToStart(false)).isTrue()

        assertThat(engine.legs).hasSize(2)
        assertThat(engine.returnLeg).isNull()
        assertThat(engine.distanceMeters).isWithin(0.001).of(open)
        assertThat(engine.roleOfWaypointAt(2)).isEqualTo(TrailStopRole.End)
        assertThat(engine.setReturnsToStart(false)).isFalse()
    }

    @Test
    fun aStopAppendedToALoopGoesInBeforeTheWayBack() {
        val engine = triangle()
        engine.setReturnsToStart(true)

        engine.append(GeoCoordinate(47.7240, 12.8350), name = "Fourth")

        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.waypoints.last().name).isEqualTo("Fourth")
        assertThat(engine.legs).hasSize(4)
        assertThat(requireNotNull(engine.returnLeg).ends)
            .isEqualTo(TrailLegEnds.between(engine.waypoints[3], engine.waypoints[0]))
    }

    @Test
    fun aStopDroppedOnTheWayBackBecomesTheLastStop() {
        val engine = triangle()
        engine.setReturnsToStart(true)
        val wayBack = requireNotNull(engine.returnLeg).ends

        engine.addStop(GeoCoordinate(47.7200, 12.8300), name = "On the way back", preferredLegEnds = wayBack)

        assertThat(engine.waypoints.map { it.name }).containsExactly("", "", "", "On the way back").inOrder()
        assertThat(engine.returnsToStart).isTrue()
        assertThat(requireNotNull(engine.returnLeg).ends.start).isEqualTo(GeoCoordinate(47.7200, 12.8300))
    }

    @Test
    fun aStopNearestTheWayBackGoesInBeforeIt() {
        val engine = triangle()
        engine.setReturnsToStart(true)

        engine.addStop(GeoCoordinate(47.7200, 12.8298), name = "West")

        assertThat(engine.waypoints.last().name).isEqualTo("West")
        assertThat(engine.legs).hasSize(4)
        assertThat(engine.returnsToStart).isTrue()
    }

    @Test
    fun offRoutePinNearEarlierLegOfLoopAppendsBeforeReturnLeg() {
        val engine = triangle()
        engine.setReturnsToStart(true)
        val nearFirstLeg = GeoCoordinate(47.7190, 12.8325)
        val pin = TrailDraftDroppedPin(coordinate = nearFirstLeg, legEnds = null)

        val promise = requireNotNull(engine.stopPromise(TrailDraftSelection.DroppedPin, pin))
        assertThat(promise.placement).isEqualTo(TrailStopPlacement.End)
        assertThat(promise.hint).isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = true))
        assertThat(promise.previewCoordinates).containsExactly(north, nearFirstLeg, south).inOrder()

        engine.addStop(nearFirstLeg, name = "Fourth", preferredLegEnds = null)
        assertThat(engine.waypoints.last().name).isEqualTo("Fourth")
        assertThat(engine.returnsToStart).isTrue()
        assertThat(requireNotNull(engine.returnLeg).ends).isEqualTo(TrailLegEnds(nearFirstLeg, south))
    }

    @Test
    fun legHitsOnLoopSplitHitLegAndKeepReturnLegLast() {
        val engine = triangle()
        engine.setReturnsToStart(true)
        val wayBack = requireNotNull(engine.returnLeg).ends
        val wayBackPin = TrailDraftDroppedPin(coordinate = GeoCoordinate(47.7200, 12.8300), legEnds = wayBack)

        val wayBackPromise = requireNotNull(engine.stopPromise(TrailDraftSelection.DroppedPin, wayBackPin))
        assertThat(wayBackPromise.placement).isEqualTo(TrailStopPlacement.Leg(2))
        assertThat(wayBackPromise.hint)
            .isEqualTo(TrailStopPlacementHint.Between(TrailStopRole.Stop(2), TrailStopRole.Start))
        assertThat(wayBackPromise.previewCoordinates)
            .containsExactly(north, wayBackPin.coordinate, south)
            .inOrder()

        val firstLeg = engine.legs.first().ends
        val firstLegPin = TrailDraftDroppedPin(coordinate = GeoCoordinate(47.7190, 12.8325), legEnds = firstLeg)
        val firstPromise = requireNotNull(engine.stopPromise(TrailDraftSelection.DroppedPin, firstLegPin))
        assertThat(firstPromise.placement).isEqualTo(TrailStopPlacement.Leg(0))
        assertThat(firstPromise.hint)
            .isEqualTo(TrailStopPlacementHint.Between(TrailStopRole.Start, TrailStopRole.Stop(1)))
        assertThat(firstPromise.previewCoordinates)
            .containsExactly(south, firstLegPin.coordinate, aside)
            .inOrder()

        engine.addStop(firstLegPin.coordinate, name = "Inserted", preferredLegEnds = firstLeg)
        assertThat(engine.waypoints[1].name).isEqualTo("Inserted")
        assertThat(requireNotNull(engine.returnLeg).ends).isEqualTo(TrailLegEnds(north, south))
    }

    @Test
    fun openingALoopMakesWayBackReferenceStaleSoStopAppends() {
        val engine = triangle()
        engine.setReturnsToStart(true)
        val wayBack = requireNotNull(engine.returnLeg).ends
        engine.setReturnsToStart(false)
        val pin = TrailDraftDroppedPin(coordinate = GeoCoordinate(47.7200, 12.8300), legEnds = wayBack)

        val promise = requireNotNull(engine.stopPromise(TrailDraftSelection.DroppedPin, pin))
        assertThat(promise.placement).isEqualTo(TrailStopPlacement.End)
        assertThat(promise.hint).isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = false))
        assertThat(promise.previewCoordinates).containsExactly(north, pin.coordinate).inOrder()

        engine.addStop(pin.coordinate, name = "Appended", preferredLegEnds = wayBack)
        assertThat(engine.waypoints.last().name).isEqualTo("Appended")
        assertThat(engine.returnsToStart).isFalse()
    }

    @Test
    fun aLoopCutBelowThreePointsIsAWayOutAgain() {
        val engine = triangle()
        engine.setReturnsToStart(true)

        engine.removeAt(1)

        assertThat(engine.returnsToStart).isFalse()
        assertThat(engine.legs).hasSize(1)
        assertThat(engine.roleOfWaypointAt(1)).isEqualTo(TrailStopRole.End)

        // Adding the third point back leaves the route open: closing it is the hiker's choice.
        engine.append(north)
        assertThat(engine.returnsToStart).isFalse()
        assertThat(engine.offersReturnToStart).isTrue()
    }

    @Test
    fun reorderingALoopKeepsItClosedBackToWhicheverPointIsNowFirst() {
        val engine = triangle()
        engine.setReturnsToStart(true)

        assertThat(engine.moveWaypoint(fromIndex = 2, toIndex = 0)).isTrue()

        assertThat(engine.returnsToStart).isTrue()
        assertThat(engine.waypoints.first().coordinate).isEqualTo(north)
        assertThat(requireNotNull(engine.returnLeg).ends)
            .isEqualTo(TrailLegEnds.between(engine.waypoints[2], engine.waypoints[0]))
    }

    @Test
    fun closingAsksTheRouterAboutTheWayBackOnly() {
        val engine = triangle()
        val outward = engine.legsAwaitingRoutes(retryingRefusals = false)
        engine.beginRouting(outward)
        for (ends in outward) engine.applyRoute(ends, TrailLegRoute.straight(ends, TrailLegSnap.Snapped))
        assertThat(engine.legsAwaitingRoutes(retryingRefusals = false)).isEmpty()

        engine.setReturnsToStart(true)

        assertThat(engine.legsAwaitingRoutes(retryingRefusals = false))
            .containsExactly(TrailLegEnds.between(engine.waypoints[2], engine.waypoints[0]))
        assertThat(engine.legs.take(2).map { it.snap }).containsExactly(TrailLegSnap.Snapped, TrailLegSnap.Snapped)
    }

    @Test
    fun aLoopIsStoredAndRestoredClosedButOneTooShortIsNot() {
        val engine = triangle()
        engine.setReturnsToStart(true)
        val stored = engine.toStoredDraft()
        assertThat(stored.returnsToStart).isTrue()

        val restored = TrailDraftEngine()
        restored.replace(stored)
        assertThat(restored.returnsToStart).isTrue()
        assertThat(restored.legs).hasSize(3)

        restored.replace(stored.copy(waypoints = stored.waypoints.take(2)))
        assertThat(restored.returnsToStart).isFalse()
        assertThat(restored.legs).hasSize(1)
    }

    @Test
    fun aSpotBesideTheStartClosesAnOpenRouteOfThreePointsOrMore() {
        val engine = triangle()

        assertThat(engine.closesLoop(besideTheStart)).isTrue()
        assertThat(engine.closesLoop(far)).isFalse()

        engine.setReturnsToStart(true)
        assertThat(engine.closesLoop(besideTheStart)).isFalse()

        val short = TrailDraftEngine().apply {
            append(south)
            append(north)
        }
        assertThat(short.closesLoop(besideTheStart)).isFalse()
    }

    @Test
    fun changingTravelModeKeepsTheLoopAndStraightensTheWayBack() {
        val engine = triangle()
        engine.setReturnsToStart(true)

        engine.setTravelMode(TrailTravelMode.CYCLING)

        assertThat(engine.returnsToStart).isTrue()
        assertThat(requireNotNull(engine.returnLeg).snap).isEqualTo(TrailLegSnap.Freehand)
        assertThat(engine.legs).hasSize(3)
    }
}
