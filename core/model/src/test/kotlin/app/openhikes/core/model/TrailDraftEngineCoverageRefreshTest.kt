package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Legs drawn without the trail graph, asked again once an offline area holds their ground: which
 * legs qualify, and what an answer that lands on them may change.
 */
class TrailDraftEngineCoverageRefreshTest {
    private val pointA = GeoCoordinate(47.7180, 12.8300)
    private val pointB = GeoCoordinate(47.7190, 12.8310)
    private val pointC = GeoCoordinate(47.7200, 12.8320)
    private val pointD = GeoCoordinate(47.7210, 12.8330)
    private val aside = GeoCoordinate(47.7195, 12.8290)
    private val noPath = TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)

    private fun engineAnswering(answers: List<TrailLegSnap>, vararg points: GeoCoordinate): TrailDraftEngine {
        val engine = TrailDraftEngine()
        points.forEach { engine.append(it) }
        val pending = engine.legsAwaitingRoutes(retryingRefusals = false)
        engine.beginRouting(pending)
        pending.zip(answers).forEach { (ends, snap) -> engine.applyRoute(ends, TrailLegRoute.straight(ends, snap)) }
        return engine
    }

    private fun pathThrough(ends: TrailLegEnds, via: GeoCoordinate): TrailLegRoute {
        val coordinates = listOf(ends.start, via, ends.end)
        return TrailLegRoute(
            coordinates = coordinates,
            distanceMeters = RouteGeometry.distanceMeters(ends.start, via) +
                RouteGeometry.distanceMeters(via, ends.end),
            snap = TrailLegSnap.Snapped
        )
    }

    @Test
    fun onlyLegsTheRouterFoundNoPathForOrCouldNotReadTheGraphForAreAskedAgain() {
        val engine = engineAnswering(
            listOf(noPath, TrailLegSnap.Refused(TrailLegOutage.OFFLINE), TrailLegSnap.Snapped),
            pointA,
            pointB,
            pointC,
            pointD
        )

        assertThat(engine.legsDrawnWithoutGraph())
            .containsExactly(TrailLegEnds(pointA, pointB), TrailLegEnds(pointB, pointC))
            .inOrder()
    }

    @Test
    fun legsTooFarApartOrOffTheNetworkKeepTheirLines() {
        val engine = engineAnswering(
            listOf(
                TrailLegSnap.Unmapped(TrailLegGap.TOO_FAR_APART),
                TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK)
            ),
            pointA,
            pointB,
            pointC
        )
        assertThat(engine.legsDrawnWithoutGraph()).isEmpty()
    }

    @Test
    fun aWalkingLegWithNoMappedPathIsAskedAgainLikeAHikingOne() {
        val engine = TrailDraftEngine()
        engine.setTravelMode(TrailTravelMode.WALKING)
        engine.append(pointA)
        engine.append(pointB)
        val ends = engine.legs.single().ends
        engine.beginRouting(listOf(ends))
        engine.applyRoute(ends, TrailLegRoute.straight(ends, noPath))

        assertThat(engine.legsDrawnWithoutGraph()).containsExactly(ends)
        assertThat(engine.refreshRoute(ends, pathThrough(ends, aside))).isTrue()
        assertThat(engine.legs.single().snap).isEqualTo(TrailLegSnap.Snapped)
    }

    @Test
    fun aDrawingOfStraightLinesTheHikerAskedForIsNeverAskedAgain() {
        val engine = engineAnswering(listOf(noPath), pointA, pointB)
        engine.setSnapsToPaths(false)

        assertThat(engine.legsDrawnWithoutGraph()).isEmpty()
        assertThat(engine.refreshRoute(TrailLegEnds(pointA, pointB), pathThrough(TrailLegEnds(pointA, pointB), aside)))
            .isFalse()
        assertThat(engine.legs.single().snap).isEqualTo(TrailLegSnap.Freehand)
    }

    @Test
    fun aFreshAnswerRedrawsTheLegAndItsDistanceButNotTheStoredDraft() {
        val engine = engineAnswering(listOf(noPath, TrailLegSnap.Snapped), pointA, pointB, pointC)
        val stored = engine.toStoredDraft()
        val before = engine.distanceMeters
        val ends = TrailLegEnds(pointA, pointB)
        val route = pathThrough(ends, aside)

        assertThat(engine.refreshRoute(ends, route)).isTrue()

        assertThat(engine.legs.first().coordinates).isEqualTo(route.coordinates)
        assertThat(engine.legs.first().snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(engine.legs.first().id).isEqualTo(engine.waypoints[1].id)
        assertThat(engine.distanceMeters)
            .isWithin(0.01)
            .of(before - ends.straightDistanceMeters + route.distanceMeters)
        assertThat(engine.distanceAlongLineToWaypointAt(1)).isWithin(0.01).of(route.distanceMeters)
        assertThat(engine.toStoredDraft()).isEqualTo(stored)
        assertThat(engine.legsDrawnWithoutGraph()).isEmpty()
    }

    @Test
    fun anAnswerThatChangesNothingOrComesForALegMovedOrAskedAnewIsRefused() {
        val engine = engineAnswering(listOf(noPath, noPath), pointA, pointB, pointC)
        val first = TrailLegEnds(pointA, pointB)
        val second = TrailLegEnds(pointB, pointC)

        assertThat(engine.refreshRoute(first, TrailLegRoute.straight(first, noPath))).isFalse()

        engine.move(waypointAt = 2, to = pointD)
        assertThat(engine.refreshRoute(second, pathThrough(second, aside))).isFalse()
        assertThat(engine.legs.map { it.ends }).doesNotContain(second)

        engine.beginRouting(listOf(first))
        assertThat(engine.refreshRoute(first, pathThrough(first, aside))).isFalse()
        assertThat(engine.legs.first().snap).isEqualTo(TrailLegSnap.Routing)
    }

    @Test
    fun aLegWhoseWayTheHikerChoseIsNeverAskedAgain() {
        val engine = TrailDraftEngine()
        engine.append(pointA)
        engine.append(pointB)
        val ends = engine.legs.single().ends
        engine.beginRouting(listOf(ends))
        engine.applyRoute(
            ends,
            TrailLegRoute(
                coordinates = ends.straightCoordinates,
                distanceMeters = ends.straightDistanceMeters,
                snap = TrailLegSnap.Refused(TrailLegOutage.OFFLINE),
                alternatives = listOf(TrailLegPath(listOf(pointA, aside, pointB), distanceMeters = 300.0))
            )
        )
        engine.chooseAlternative(legIndex = 0, alternativeIndex = 0)

        assertThat(engine.legsDrawnWithoutGraph()).isEmpty()
        assertThat(engine.refreshRoute(ends, pathThrough(ends, pointC))).isFalse()
        assertThat(engine.legs.single().coordinates).containsExactly(pointA, aside, pointB).inOrder()
    }

    @Test
    fun aStopPutBackAfterTheGraphChangedIsAskedAgainRatherThanDrawnFromTheOldAnswer() {
        val engine = engineAnswering(listOf(noPath), pointA, pointB)
        engine.move(waypointAt = 1, to = pointC)
        engine.move(waypointAt = 1, to = pointB)
        assertThat(engine.legs.single().snap).isEqualTo(noPath)

        engine.move(waypointAt = 1, to = pointC)
        engine.forgetLegsDrawnWithoutGraph()
        engine.move(waypointAt = 1, to = pointB)

        assertThat(engine.legs.single().snap).isEqualTo(TrailLegSnap.Freehand)
        assertThat(engine.legsAwaitingRoutes(retryingRefusals = false)).containsExactly(TrailLegEnds(pointA, pointB))
    }

    @Test
    fun aRefusalAskedAgainNeverReplacesTheAnswerALegHas() {
        val engine = engineAnswering(
            listOf(noPath, TrailLegSnap.Refused(TrailLegOutage.OFFLINE)),
            pointA,
            pointB,
            pointC
        )
        val first = TrailLegEnds(pointA, pointB)
        val second = TrailLegEnds(pointB, pointC)

        val offline = TrailLegSnap.Refused(TrailLegOutage.OFFLINE)
        val unavailable = TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE)

        // An area that holds only part of the leg's ground, and no signal for the rest.
        assertThat(engine.refreshRoute(first, TrailLegRoute.straight(first, offline))).isFalse()
        assertThat(engine.refreshRoute(second, TrailLegRoute.straight(second, unavailable))).isFalse()

        assertThat(engine.legs.map { it.snap }).containsExactly(noPath, offline).inOrder()
    }

    @Test
    fun aFreshAnswerLandsOnEveryLegBetweenTheSameTwoSpots() {
        val engine = engineAnswering(listOf(noPath, noPath, noPath), pointA, pointB, pointA, pointB)
        val there = TrailLegEnds(pointA, pointB)
        val route = pathThrough(there, aside)

        assertThat(engine.refreshRoute(there, route)).isTrue()

        assertThat(engine.legs.map { it.snap })
            .containsExactly(TrailLegSnap.Snapped, noPath, TrailLegSnap.Snapped)
            .inOrder()
        assertThat(engine.legsDrawnWithoutGraph()).containsExactly(TrailLegEnds(pointB, pointA))
    }
}
