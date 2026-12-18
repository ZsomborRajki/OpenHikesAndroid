package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailDraftEngineTest {
    private val pointA = GeoCoordinate(47.7180, 12.8300)
    private val pointB = GeoCoordinate(47.7190, 12.8310)
    private val pointC = GeoCoordinate(47.7200, 12.8320)
    private val pointMid = GeoCoordinate(47.7185, 12.8305)

    @Test
    fun emptyDraftOpensWithStartAndDestinationSlotsAndCannotBeSaved() {
        val engine = TrailDraftEngine()

        assertThat(engine.isEmpty).isTrue()
        assertThat(engine.canBeSaved).isFalse()
        assertThat(engine.slots).containsExactly(
            TrailStopSlot.Open(TrailStopRole.Start),
            TrailStopSlot.Open(TrailStopRole.End)
        ).inOrder()
    }

    @Test
    fun fillingDestinationFirstKeepsStartOpenAndAssignsEndRole() {
        val engine = TrailDraftEngine()
        engine.fill(TrailStopRole.End, pointB, name = "Summit")

        assertThat(engine.startIsOpen).isTrue()
        assertThat(engine.canBeSaved).isFalse()
        assertThat(engine.roleOfWaypointAt(0)).isEqualTo(TrailStopRole.End)
        assertThat(engine.slots.first()).isEqualTo(TrailStopSlot.Open(TrailStopRole.Start))

        engine.fill(TrailStopRole.Start, pointA, name = "Trailhead")
        assertThat(engine.startIsOpen).isFalse()
        assertThat(engine.canBeSaved).isTrue()
        assertThat(engine.waypoints.map { it.name }).containsExactly("Trailhead", "Summit").inOrder()
    }

    @Test
    fun deletingStartOfTwoPointRouteKeepsDestinationAndReopensStart() {
        val engine = TrailDraftEngine()
        engine.append(pointA, name = "Start Spot")
        engine.append(pointB, name = "End Spot")

        engine.removeAt(0)

        assertThat(engine.waypoints).hasSize(1)
        assertThat(engine.waypoints[0].name).isEqualTo("End Spot")
        assertThat(engine.startIsOpen).isTrue()
        assertThat(engine.roleOfWaypointAt(0)).isEqualTo(TrailStopRole.End)
        assertThat(engine.canBeSaved).isFalse()
    }

    @Test
    fun addStopFillsOpenFieldsFirstThenInsertsIntoPreferredOrNearestLeg() {
        val engine = TrailDraftEngine()
        engine.addStop(pointA, name = "A")
        engine.addStop(pointC, name = "C")
        val originalEnds = engine.legs.first().ends

        engine.addStop(pointMid, name = "Mid", preferredLegEnds = originalEnds)

        assertThat(engine.waypoints.map { it.name }).containsExactly("A", "Mid", "C").inOrder()
        assertThat(engine.roleOfWaypointAt(0)).isEqualTo(TrailStopRole.Start)
        assertThat(engine.roleOfWaypointAt(1)).isEqualTo(TrailStopRole.Stop(1))
        assertThat(engine.roleOfWaypointAt(2)).isEqualTo(TrailStopRole.End)
    }

    @Test
    fun addStopWithNoLegHitAppendsBeyondDestination() {
        val engine = TrailDraftEngine()
        engine.addStop(GeoCoordinate(47.00, 12.0), name = "A")
        engine.addStop(GeoCoordinate(47.01, 12.0), name = "B")
        engine.addStop(GeoCoordinate(47.02, 12.0), name = "C", preferredLegEnds = null)

        assertThat(engine.waypoints.map { it.name }).containsExactly("A", "B", "C").inOrder()
    }

    @Test
    fun placementFillsOpenStartAndDestinationBeforeAppendingOrSplittingLeg() {
        val engine = TrailDraftEngine()
        assertThat(engine.placement(pointA)).isEqualTo(TrailStopPlacement.Field(TrailStopRole.Start))
        assertThat(engine.previewCoordinates(TrailStopPlacement.Field(TrailStopRole.Start), pointA)).isEmpty()
        assertThat(engine.placementHint(TrailStopPlacement.Field(TrailStopRole.Start))).isNull()

        engine.addStop(pointA, name = "A")
        val openEndPlacement = engine.placement(pointC)
        assertThat(openEndPlacement).isEqualTo(TrailStopPlacement.Field(TrailStopRole.End))
        assertThat(engine.previewCoordinates(openEndPlacement, pointC)).containsExactly(pointA, pointC).inOrder()
        assertThat(engine.placementHint(openEndPlacement)).isNull()

        engine.addStop(pointC, name = "C")
        val distant = GeoCoordinate(47.7240, 12.8360)
        val appendPlacement = engine.placement(distant, preferredLegEnds = null)
        assertThat(appendPlacement).isEqualTo(TrailStopPlacement.End)
        assertThat(engine.previewCoordinates(appendPlacement, distant)).containsExactly(pointC, distant).inOrder()
        assertThat(engine.placementHint(appendPlacement)).isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = false))

        val legEnds = engine.legs.first().ends
        val legPlacement = engine.placement(pointMid, preferredLegEnds = legEnds)
        assertThat(legPlacement).isEqualTo(TrailStopPlacement.Leg(0))
        assertThat(engine.previewCoordinates(legPlacement, pointMid))
            .containsExactly(pointA, pointMid, pointC)
            .inOrder()
        assertThat(engine.placementHint(legPlacement))
            .isEqualTo(TrailStopPlacementHint.Between(TrailStopRole.Start, TrailStopRole.End))

        engine.addStop(pointMid, name = "Mid", preferredLegEnds = legEnds)
        assertThat(engine.waypoints.map { it.name }).containsExactly("A", "Mid", "C").inOrder()
    }

    @Test
    fun placementFillsOpenStartBeforeExistingDestination() {
        val engine = TrailDraftEngine()
        engine.fill(TrailStopRole.End, pointB, name = "B")

        val openStartPlacement = engine.placement(pointA)
        assertThat(openStartPlacement).isEqualTo(TrailStopPlacement.Field(TrailStopRole.Start))
        assertThat(engine.placementHint(openStartPlacement)).isNull()
        assertThat(engine.previewCoordinates(openStartPlacement, pointA)).containsExactly(pointA, pointB).inOrder()

        engine.addStop(pointA, name = "A")
        assertThat(engine.startIsOpen).isFalse()
        assertThat(engine.waypoints.map { it.name }).containsExactly("A", "B").inOrder()
    }

    @Test
    fun staleLegReferenceAppendsInsteadOfSplittingAnotherLeg() {
        val engine = TrailDraftEngine()
        engine.addStop(pointA, name = "A")
        engine.addStop(pointB, name = "B")
        engine.addStop(pointC, name = "C")
        val staleEnds = engine.legs[1].ends
        engine.removeAt(1)

        val nearRemaining = GeoCoordinate(47.7190, 12.8312)
        val promise = requireNotNull(
            engine.stopPromise(
                selection = TrailDraftSelection.DroppedPin,
                droppedPin = TrailDraftDroppedPin(coordinate = nearRemaining, legEnds = staleEnds)
            )
        )
        assertThat(promise.placement).isEqualTo(TrailStopPlacement.End)
        assertThat(promise.hint).isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = false))
        assertThat(promise.previewCoordinates).containsExactly(pointC, nearRemaining).inOrder()

        engine.addStop(nearRemaining, name = "D", preferredLegEnds = staleEnds)
        assertThat(engine.waypoints.map { it.name }).containsExactly("A", "C", "D").inOrder()
    }

    @Test
    fun onLineWithinMetersSplitsNearestLegOnlyWithinReach() {
        val engine = TrailDraftEngine()
        engine.addStop(pointA, name = "A")
        engine.addStop(pointC, name = "C")
        val besideLine = GeoCoordinate(47.7190, 12.8312)
        val farOffLine = GeoCoordinate(47.7300, 12.8450)

        assertThat(engine.placement(besideLine, onLineWithinMeters = 50.0)).isEqualTo(TrailStopPlacement.Leg(0))
        assertThat(engine.placement(farOffLine, onLineWithinMeters = 50.0)).isEqualTo(TrailStopPlacement.End)
    }

    @Test
    fun stopPromiseHidesPreviewWhenDismissedAndHonorsClosingLoopBesideStart() {
        val engine = TrailDraftEngine()
        engine.append(pointA, name = "A")
        engine.append(pointB, name = "B")
        engine.append(pointC, name = "C")
        val nearStart = GeoCoordinate(pointA.latitude + 0.0003, pointA.longitude)
        val pin = TrailDraftDroppedPin(coordinate = nearStart, legEnds = null)

        assertThat(engine.stopPromise(selection = null, droppedPin = pin)).isNull()

        val loopPromise = requireNotNull(engine.stopPromise(TrailDraftSelection.DroppedPin, pin))
        assertThat(loopPromise.offersClosingLoop).isTrue()
        assertThat(loopPromise.placement).isEqualTo(TrailStopPlacement.End)
        assertThat(loopPromise.hint).isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = false))
        assertThat(loopPromise.previewCoordinates).containsExactly(pointC, pointA).inOrder()

        val startPromise = requireNotNull(
            engine.stopPromise(TrailDraftSelection.Stop(engine.waypoints.first().id), null)
        )
        assertThat(startPromise.offersClosingLoop).isTrue()
        assertThat(startPromise.previewCoordinates).containsExactly(pointC, pointA).inOrder()

        val endPromise = requireNotNull(
            engine.stopPromise(TrailDraftSelection.Stop(engine.waypoints.last().id), null)
        )
        assertThat(endPromise.offersClosingLoop).isFalse()
        assertThat(endPromise.previewCoordinates).isEmpty()
    }

    @Test
    fun memoRestoresSnappedShapeAfterDeleteAndReinsertAndRespectsSnappingToggle() {
        val engine = TrailDraftEngine()
        engine.append(pointA)
        engine.append(pointB)
        val ends = engine.legs.first().ends
        val bent = listOf(pointA, pointMid, pointB)
        val bentDistance = RouteGeometry.lengthMeters(bent)
        engine.beginRouting(listOf(ends))
        engine.applyRoute(
            ends,
            TrailLegRoute(coordinates = bent, distanceMeters = bentDistance, snap = TrailLegSnap.Snapped)
        )
        assertThat(engine.legs.first().snap).isEqualTo(TrailLegSnap.Snapped)

        // Delete B and re-add B -> memo restores snapped geometry immediately.
        engine.removeAt(1)
        engine.append(pointB)
        assertThat(engine.legs.first().snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(engine.legs.first().coordinates).isEqualTo(bent)

        // Turning snapping off straightens and keeps stops.
        engine.setSnapsToPaths(false)
        assertThat(engine.waypoints).hasSize(2)
        assertThat(engine.legs.first().snap).isEqualTo(TrailLegSnap.Freehand)
        assertThat(engine.legs.first().coordinates).containsExactly(pointA, pointB).inOrder()
    }

    @Test
    fun chosenAlternativeSurvivesPersistRestoreAndReroute() {
        val engine = TrailDraftEngine()
        engine.append(pointA)
        engine.append(pointC)
        val ends = engine.legs.first().ends
        val mainShape = listOf(pointA, GeoCoordinate(47.7190, 12.8300), pointC)
        val altShape = listOf(pointA, GeoCoordinate(47.7190, 12.8325), pointC)
        val route = TrailLegRoute(
            coordinates = mainShape,
            distanceMeters = RouteGeometry.lengthMeters(mainShape),
            snap = TrailLegSnap.Snapped,
            alternatives = listOf(TrailLegPath(altShape, RouteGeometry.lengthMeters(altShape)))
        )

        engine.beginRouting(listOf(ends))
        engine.applyRoute(ends, route)
        assertThat(engine.chooseAlternative(legIndex = 0, alternativeIndex = 0)).isTrue()
        assertThat(engine.legs.first().coordinates).isEqualTo(altShape)

        val stored = engine.toStoredDraft()
        val restored = TrailDraftEngine().apply { replace(stored) }
        restored.beginRouting(listOf(ends))
        restored.applyRoute(ends, route)
        assertThat(restored.legs.first().coordinates).isEqualTo(altShape)
        assertThat(restored.legs.first().alternatives.first().coordinates).isEqualTo(mainShape)
    }

    @Test
    fun travelModeChangeStraightensAndClearsMemoAndChoices() {
        val engine = TrailDraftEngine()
        engine.append(pointA)
        engine.append(pointB)
        val ends = engine.legs.first().ends
        engine.beginRouting(listOf(ends))
        engine.applyRoute(
            ends,
            TrailLegRoute(listOf(pointA, pointMid, pointB), 120.0, TrailLegSnap.Snapped)
        )

        engine.setTravelMode(TrailTravelMode.WALKING)

        assertThat(engine.travelMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(engine.waypoints).hasSize(2)
        assertThat(engine.legs.first().snap).isEqualTo(TrailLegSnap.Freehand)
    }

    @Test
    fun aModeTrailMakerDoesNotOfferIsDrawnInWalking() {
        for (hidden in listOf(TrailTravelMode.CYCLING, TrailTravelMode.DRIVING)) {
            val engine = TrailDraftEngine()
            engine.append(pointA)
            engine.append(pointB)

            assertThat(engine.setTravelMode(hidden)).isTrue()
            assertThat(engine.travelMode).isEqualTo(TrailTravelMode.WALKING)
            assertThat(engine.toStoredDraft().travelMode).isEqualTo(TrailTravelMode.WALKING)
            // Already walking, so nothing changes and no leg is asked again.
            engine.beginRouting(engine.legsAwaitingRoutes(retryingRefusals = false))
            assertThat(engine.setTravelMode(hidden)).isFalse()
            assertThat(engine.legs.single().snap).isEqualTo(TrailLegSnap.Routing)
        }
    }

    @Test
    fun aDrawingKeptInCyclingOrDrivingOpensInWalkingWithItsStopsLoopAndChoiceOfStraightLines() {
        val stops = listOf(
            TrailWaypoint.at(pointA, name = "Car Park", id = "a"),
            TrailWaypoint.at(pointB, name = "Hut", id = "b"),
            TrailWaypoint.at(pointC, name = "Summit", id = "c")
        )
        val ridden = TrailLegChoice(
            start = pointA,
            end = pointB,
            coordinates = listOf(pointA, pointMid, pointB),
            distanceMeters = 200.0
        )
        for (hidden in listOf(TrailTravelMode.CYCLING, TrailTravelMode.DRIVING)) {
            for (following in listOf(true, false)) {
                val engine = TrailDraftEngine()
                engine.replace(
                    StoredTrailDraft(
                        waypoints = stops,
                        snapsToPaths = following,
                        travelMode = hidden,
                        chosenLegs = listOf(ridden),
                        returnsToStart = true
                    )
                )

                assertThat(engine.travelMode).isEqualTo(TrailTravelMode.WALKING)
                assertThat(engine.waypoints.map { it.id }).containsExactly("a", "b", "c").inOrder()
                assertThat(engine.returnsToStart).isTrue()
                assertThat(engine.snapsToPaths).isEqualTo(following)
                // A way chosen for the bike or the car is not one walking offered.
                assertThat(engine.chosenLegs).isEmpty()
                assertThat(engine.legs.map { it.snap }.distinct()).containsExactly(TrailLegSnap.Freehand)
                assertThat(engine.legsAwaitingRoutes(retryingRefusals = false)).hasSize(if (following) 3 else 0)
                assertThat(engine.toStoredDraft().travelMode).isEqualTo(TrailTravelMode.WALKING)
            }
        }
    }

    @Test
    fun dragWithoutMovementPreservesNameWhileActualMoveClearsName() {
        val engine = TrailDraftEngine()
        engine.append(pointA, name = "Car Park")
        engine.append(pointB, name = "Hut")

        assertThat(engine.beginDrag(0)).isTrue()
        assertThat(engine.endDrag()).isFalse()
        assertThat(engine.waypoints[0].name).isEqualTo("Car Park")

        assertThat(engine.beginDrag(0)).isTrue()
        assertThat(engine.moveDrag(pointMid)).isTrue()
        assertThat(engine.endDrag()).isTrue()
        assertThat(engine.waypoints[0].coordinate).isEqualTo(pointMid)
        assertThat(engine.waypoints[0].name).isEmpty()
    }

    @Test
    fun describeIgnoresAlreadyNamedOrMovedStops() {
        val engine = TrailDraftEngine()
        engine.append(pointA)
        val id = engine.waypoints.first().id

        assertThat(engine.describe(id, pointB, "Stale Name")).isFalse()
        assertThat(engine.describe(id, pointA, "Valley Trailhead")).isTrue()
        assertThat(engine.waypoints.first().name).isEqualTo("Valley Trailhead")
        assertThat(engine.describe(id, pointA, "Overwrite Attempt")).isFalse()
        assertThat(engine.waypoints.first().name).isEqualTo("Valley Trailhead")
    }

    @Test
    fun measureRecordsAHeightOnlyForAStopStillStandingWhereItWasAsked() {
        val engine = TrailDraftEngine()
        engine.append(pointA, name = "Car Park")
        engine.append(pointB)
        val named = engine.waypoints[0].id
        val unnamed = engine.waypoints[1].id

        // A stop the hiker named is measured too: its height is said under its name.
        assertThat(engine.measure(named, pointA, 612.0)).isTrue()
        assertThat(engine.measure(unnamed, pointC, 700.0)).isFalse()
        assertThat(engine.measure(unnamed, pointB, Double.NaN)).isFalse()
        assertThat(engine.measure(unnamed, pointB, 640.0)).isTrue()
        assertThat(engine.waypoints.map { it.heightMeters }).containsExactly(612.0, 640.0).inOrder()
        assertThat(engine.waypoints[0].name).isEqualTo("Car Park")

        engine.removeById(unnamed)
        assertThat(engine.measure(unnamed, pointB, 640.0)).isFalse()
    }

    @Test
    fun movingAStopForgetsItsHeightWhileReorderingKeepsIt() {
        val engine = TrailDraftEngine()
        engine.append(pointA)
        engine.append(pointB)
        engine.append(pointC)
        engine.measure(engine.waypoints[0].id, pointA, 600.0)
        engine.measure(engine.waypoints[2].id, pointC, 700.0)

        assertThat(engine.moveWaypoint(fromIndex = 2, toIndex = 1)).isTrue()
        assertThat(engine.waypoints.map { it.heightMeters }).containsExactly(600.0, 700.0, null).inOrder()

        assertThat(engine.move(waypointAt = 0, to = pointMid)).isTrue()
        assertThat(engine.waypoints[0].heightMeters).isNull()
        assertThat(engine.toStoredDraft().waypoints[1].heightMeters).isEqualTo(700.0)
    }

    @Test
    fun worstLegSnapPrioritizesRefusedOverDegradedOverRouting() {
        val engine = TrailDraftEngine()
        engine.append(pointA)
        engine.append(pointB)
        engine.append(pointC)
        val firstEnds = engine.legs[0].ends
        val secondEnds = engine.legs[1].ends

        engine.beginRouting(listOf(firstEnds, secondEnds))
        assertThat(engine.worstLegSnap).isEqualTo(TrailLegSnap.Routing)

        engine.applyRoute(
            firstEnds,
            TrailLegRoute.straight(firstEnds, TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        )
        assertThat(engine.worstLegSnap).isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))

        engine.applyRoute(secondEnds, TrailLegRoute.straight(secondEnds, TrailLegSnap.Refused(TrailLegOutage.OFFLINE)))
        assertThat(engine.worstLegSnap).isEqualTo(TrailLegSnap.Refused(TrailLegOutage.OFFLINE))
        assertThat(engine.hasRetryableLegs).isTrue()
        assertThat(engine.legsAwaitingRoutes(retryingRefusals = false)).isEmpty()
        assertThat(engine.legsAwaitingRoutes(retryingRefusals = true)).containsExactly(secondEnds)
    }

    @Test
    fun memoEvictsOldestEntriesBeyondCapacity() {
        val memo = TrailLegMemo()
        for (i in 0 until TrailLegMemo.CAPACITY + 5) {
            val ends = TrailLegEnds(
                GeoCoordinate(47.0 + i * 0.001, 12.0),
                GeoCoordinate(47.0 + i * 0.001, 12.001)
            )
            memo.remember(
                TrailLeg(
                    id = "leg-$i",
                    ends = ends,
                    coordinates = ends.straightCoordinates,
                    distanceMeters = ends.straightDistanceMeters,
                    snap = TrailLegSnap.Snapped
                )
            )
        }

        assertThat(memo.size).isEqualTo(TrailLegMemo.CAPACITY)
        val evicted = TrailLegEnds(GeoCoordinate(47.0, 12.0), GeoCoordinate(47.0, 12.001))
        assertThat(memo.leg(evicted, arrivingAtId = "x")).isNull()
    }
}
