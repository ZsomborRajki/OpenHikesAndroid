package app.openhikes.feature.routeedit

import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LineForks
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditSources
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.RouteTrimLine
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * A stretch pulled on the map is bounded by the trail forks either side of it, and by bends and the
 * map's reach where no trail graph was read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteEditForkBoundsTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val reach = 70.0

    /** A straight path 600 m due north. */
    private val straightRoute = listOf(
        RouteCoordinate(latitude = 47.0, longitude = 12.0),
        RouteCoordinate(latitude = 47.0 + 600.0 / RouteGeometry.METERS_PER_DEGREE_LATITUDE, longitude = 12.0)
    )

    private val straightHike = Hike(
        id = HikeId("straight"),
        title = "Straight",
        distanceMeters = RouteGeometry.routeLengthMeters(straightRoute),
        dateEpochMillis = 1_780_000_000_000L,
        route = straightRoute
    )

    private fun northOf(meters: Double) =
        GeoCoordinate(latitude = 47.0 + meters / RouteGeometry.METERS_PER_DEGREE_LATITUDE, longitude = 12.0)

    private fun session(bends: List<Double> = emptyList(), forks: LineForks? = null): RouteEditSession {
        val session = RouteEditSession(straightHike.id)
        session.applyLoaded(
            hike = straightHike,
            loadedSources = RouteEditSources(straightRoute),
            measured = RouteTrimLine.measureRoute(straightRoute),
            junctions = bends
        )
        assertThat(session.applyForks(session.lineRevision, forks)).isTrue()
        return session
    }

    private fun ClosedFloatingPointRange<Double>?.assertIs(start: Double, end: Double) {
        val range = requireNotNull(this)
        assertThat(range.start).isWithin(0.01).of(start)
        assertThat(range.endInclusive).isWithin(0.01).of(end)
    }

    @Test
    fun twoForksOnAStraightPathBoundThePullWhereTheBendsWouldNot() {
        val session = session(bends = listOf(260.0), forks = LineForks(forkMeters = listOf(150.0, 420.0)))

        session.pullBounds(aroundMeters = 300.0, reachMeters = reach).assertIs(150.0, 420.0)
    }

    @Test
    fun bendWithNoForkOnReadGroundDoesNotCutThePullShort() {
        val session = session(bends = listOf(260.0), forks = LineForks(forkMeters = emptyList()))

        session.pullBounds(aroundMeters = 300.0, reachMeters = reach).assertIs(230.0, 370.0)
    }

    @Test
    fun withNoGraphAPullIsBoundedAsBeforeByBendsAndReach() {
        val session = session(bends = listOf(260.0), forks = null)

        session.pullBounds(aroundMeters = 300.0, reachMeters = reach).assertIs(260.0, 370.0)
    }

    @Test
    fun unreadGroundFallsBackToBendsAndReachOnThatSideOnly() {
        val forks = LineForks(forkMeters = listOf(150.0, 450.0), uncoveredMeters = listOf(320.0..600.0))

        session(forks = forks).pullBounds(aroundMeters = 300.0, reachMeters = reach).assertIs(150.0, 370.0)
        session(bends = listOf(340.0), forks = forks)
            .pullBounds(aroundMeters = 300.0, reachMeters = reach)
            .assertIs(150.0, 340.0)
        // A bend on read ground is no bound, even with unread ground beyond it.
        session(bends = listOf(250.0), forks = forks)
            .pullBounds(aroundMeters = 300.0, reachMeters = reach)
            .assertIs(150.0, 370.0)
    }

    @Test
    fun forkRightAtTheGrabIsPassedForTheNextOne() {
        val session = session(forks = LineForks(forkMeters = listOf(150.0, 298.0, 302.0, 420.0)))

        session.pullBounds(aroundMeters = 300.0, reachMeters = reach).assertIs(150.0, 420.0)
    }

    @Test
    fun aTrimHoldsAForkBoundToWhatIsKept() {
        val session = session(forks = LineForks(forkMeters = listOf(150.0, 420.0)))
        session.moveHandle(RouteTrimHandle.START, 200.0)
        session.moveHandle(RouteTrimHandle.END, 380.0)

        session.pullBounds(aroundMeters = 300.0, reachMeters = reach).assertIs(200.0, 380.0)
    }

    @Test
    fun forksAskedForAnEarlierLineAreRefused() {
        val session = session(forks = null)
        val stale = session.lineRevision - 1

        assertThat(session.applyForks(stale, LineForks(forkMeters = listOf(150.0, 420.0)))).isFalse()
        session.pullBounds(aroundMeters = 300.0, reachMeters = reach).assertIs(230.0, 370.0)
    }

    private data class Harness(
        val viewModel: RouteEditViewModel,
        val router: FakeRouteStretchRouter,
        val overlayState: RouteEditOverlayState
    )

    private fun TestScope.openEditor(router: FakeRouteStretchRouter): Harness {
        val overlayState = RouteEditOverlayState()
        val viewModel = RouteEditViewModel(
            rawHikeId = straightHike.id.value,
            hikeRepository = FakeHikeRepository(listOf(straightHike)),
            userSettingsRepository = FakeUserSettingsRepository(),
            trailWalkController = FakeTrailWalkController(),
            routeStretchRouter = router,
            mapClaimCoordinator = MapClaimCoordinator(),
            routeEditOverlayState = overlayState,
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return Harness(viewModel, router, overlayState)
    }

    /** The ends of the band a pull grabbed [atMeters] along the line shows, in metres north. */
    private fun Harness.previewedEnds(atMeters: Double): Pair<Double, Double> {
        val handler = requireNotNull(overlayState.interactionHandler)
        assertThat(handler.onBeginPull(northOf(atMeters), reachMeters = reach)).isTrue()
        val band = requireNotNull(overlayState.overlay.value).pullBandCoordinates
        val metersNorth = { point: GeoCoordinate -> (point.latitude - 47.0) * RouteGeometry.METERS_PER_DEGREE_LATITUDE }
        return metersNorth(band.first()) to metersNorth(band.last())
    }

    @Test
    fun previewAndAppliedReplacementShareTheForkBounds() = runTest(testDispatcher) {
        val router = FakeRouteStretchRouter().apply {
            forksHandler = { LineForks(forkMeters = listOf(150.0, 420.0)) }
        }
        val harness = openEditor(router)
        assertThat(router.forkRequests).hasSize(1)

        val (start, end) = harness.previewedEnds(atMeters = 300.0)
        assertThat(start).isWithin(0.01).of(150.0)
        assertThat(end).isWithin(0.01).of(420.0)
        val via = GeoCoordinate(latitude = northOf(300.0).latitude, longitude = 12.001)
        requireNotNull(harness.overlayState.interactionHandler).onEndPull(via, movedEnough = true)
        advanceUntilIdle()

        val (from, to, through) = router.requests.single()
        assertThat(from.latitude).isWithin(1e-9).of(northOf(150.0).latitude)
        assertThat(to.latitude).isWithin(1e-9).of(northOf(420.0).latitude)
        assertThat(through).isEqualTo(via)
        assertThat(harness.viewModel.uiState.value.hasSteps).isTrue()
        // The pulled line is a new line: its forks are asked for again.
        assertThat(router.forkRequests).hasSize(2)
    }

    @Test
    fun lateForksForALineSinceReversedOrUndoneAreDropped() = runTest(testDispatcher) {
        val answers = ArrayDeque<CompletableDeferred<LineForks?>>()
        val router = FakeRouteStretchRouter().apply {
            forksHandler = { CompletableDeferred<LineForks?>().also(answers::addLast).await() }
        }
        val harness = openEditor(router)
        val firstAnswer = answers.removeFirst()

        harness.viewModel.onAction(RouteEditAction.ReverseRoute)
        advanceUntilIdle()
        assertThat(router.forkRequests).hasSize(2)
        assertThat(router.forkRequests[1].coordinates.first().latitude)
            .isWithin(1e-9)
            .of(straightRoute.last().latitude)
        firstAnswer.complete(LineForks(forkMeters = listOf(150.0, 420.0)))
        advanceUntilIdle()

        // Still bounded by the map's reach, the reversed line running south: the forks were the unreversed line's.
        harness.previewedEnds(atMeters = 300.0).let { (start, end) ->
            assertThat(start).isWithin(0.01).of(370.0)
            assertThat(end).isWithin(0.01).of(230.0)
        }
        requireNotNull(harness.overlayState.interactionHandler).onCancelPull()

        // The reversed line's own forks, measured from its northern start, do bound it.
        answers.removeFirst().complete(LineForks(forkMeters = listOf(180.0, 450.0)))
        advanceUntilIdle()
        harness.previewedEnds(atMeters = 300.0).let { (start, end) ->
            assertThat(start).isWithin(0.01).of(600.0 - 180.0)
            assertThat(end).isWithin(0.01).of(600.0 - 450.0)
        }
        requireNotNull(harness.overlayState.interactionHandler).onCancelPull()

        harness.viewModel.onAction(RouteEditAction.UndoStep)
        advanceUntilIdle()
        assertThat(router.forkRequests).hasSize(3)
        // Undone to the first line, whose forks are not read yet: reach again, not the reversed line's forks.
        harness.previewedEnds(atMeters = 300.0).let { (start, end) ->
            assertThat(start).isWithin(0.01).of(230.0)
            assertThat(end).isWithin(0.01).of(370.0)
        }
    }
}
