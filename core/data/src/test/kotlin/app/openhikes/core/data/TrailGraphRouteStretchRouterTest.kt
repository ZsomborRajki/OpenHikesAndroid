package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.testing.FakeTrailLegRouter
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TrailGraphRouteStretchRouterTest {
    private val from = GeoCoordinate(47.7000, 12.8000)
    private val through = GeoCoordinate(47.7040, 12.8030)
    private val to = GeoCoordinate(47.7080, 12.8000)

    private fun routerSnapping(snapFor: (start: GeoCoordinate) -> TrailLegSnap) = FakeTrailLegRouter(
        handler = { ends, _ -> TrailLegRoute.straight(ends, snapFor(ends.start)) }
    )

    @Test
    fun pullThroughSpotIsMappedOnlyWhenBothLegsSnap() = runTest {
        val legRouter = routerSnapping { TrailLegSnap.Snapped }
        val router = TrailGraphRouteStretchRouter(legRouter)

        val way = requireNotNull(router.routeWay(from, to, through = through))

        assertThat(way.isMapped).isTrue()
        assertThat(way.coordinates).containsExactly(from, through, to).inOrder()
        assertThat(legRouter.requestedLegs.map { it.first.start to it.first.end })
            .containsExactly(from to through, through to to)
            .inOrder()
    }

    @Test
    fun pullWhoseSecondLegCannotSnapIsNotMapped() = runTest {
        val router = TrailGraphRouteStretchRouter(
            routerSnapping { start ->
                if (start == from) TrailLegSnap.Snapped else TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)
            }
        )

        val way = requireNotNull(router.routeWay(from, to, through = through))

        assertThat(way.isMapped).isFalse()
        assertThat(way.coordinates).containsExactly(from, through, to).inOrder()
    }

    @Test
    fun pullWhoseFirstLegIsRefusedIsNotMapped() = runTest {
        val router = TrailGraphRouteStretchRouter(
            routerSnapping { start ->
                if (start == from) TrailLegSnap.Refused(TrailLegOutage.OFFLINE) else TrailLegSnap.Snapped
            }
        )

        val way = requireNotNull(router.routeWay(from, to, through = through))

        assertThat(way.isMapped).isFalse()
    }

    @Test
    fun singleLegWayIsMappedOnlyWhenItSnaps() = runTest {
        val snapped = TrailGraphRouteStretchRouter(routerSnapping { TrailLegSnap.Snapped })
        val unmapped = TrailGraphRouteStretchRouter(
            routerSnapping { TrailLegSnap.Unmapped(TrailLegGap.TOO_FAR_APART) }
        )

        assertThat(requireNotNull(snapped.routeWay(from, to)).isMapped).isTrue()
        assertThat(requireNotNull(unmapped.routeWay(from, to)).isMapped).isFalse()
    }

    @Test
    fun wayWithoutHikingRoutingIsStraightAndNotMapped() = runTest {
        val router = TrailGraphRouteStretchRouter(FakeTrailLegRouter(supportedModes = setOf(TrailTravelMode.CYCLING)))

        val way = requireNotNull(router.routeWay(from, to, through = through))

        assertThat(way.isMapped).isFalse()
        assertThat(way.coordinates).containsExactly(from, through, to).inOrder()
    }
}
