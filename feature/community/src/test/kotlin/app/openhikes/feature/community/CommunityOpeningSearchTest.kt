package app.openhikes.feature.community

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.MainDispatcherRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The one search *Community trails* owes when it is turned on with the map zoomed out too far. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityOpeningSearchTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val center = GeoCoordinate(47.674, 13.019)
    private val scope by lazy { TestScope(mainDispatcherRule.testDispatcher) }
    private val camera = MapCameraTracker()
    private val trails = FakeCuratedTrailSource(
        CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.almbachklammTrail()))
    )
    private val commons = FakeCommonsPhotoSource()
    private val store by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CommunitySessionStore(
            context = context,
            curatedTrailSource = trails,
            commonsPhotoSource = commons,
            stopPlaceSearchSource = NoNames,
            stagingManager = CommunityStagingManager(context, mainDispatcherRule.testDispatcher),
            mapCameraTracker = camera,
            communityOverlayState = CommunityOverlayState(),
            applicationScope = scope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
    }

    @Test
    fun zoomingInRunsTheSearchOnceAndMovingOnAsksNothing() {
        openZoomedOut()
        rest()
        assertThat(trails.requestedAreas).isEmpty()
        assertThat(store.snapshot.value.isZoomTooWide).isTrue()

        moveTo(zoom = 12.5)
        rest()
        assertThat(store.snapshot.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        assertThat(store.snapshot.value.isZoomTooWide).isFalse()
        assertThat(trails.requestedAreas.map { it.center }).containsExactly(center)

        moveTo(zoom = 5.0)
        rest()
        moveTo(zoom = 13.0, at = GeoCoordinate(47.9, 13.4))
        rest()
        assertThat(trails.requestedAreas).hasSize(1)
        assertThat(commons.areaRequests).hasSize(1)
    }

    @Test
    fun aPinchSearchesWhereItEndsAndTheListSaysToZoomInUntilThen() {
        openZoomedOut()
        var zoom = 5.0
        while (zoom < 13.0) {
            zoom += 0.5
            moveTo(zoom)
            scope.advanceTimeBy(CommunitySessionStore.ZOOM_REST_MILLIS / 2)
            scope.runCurrent()
            assertThat(trails.requestedAreas).isEmpty()
            assertThat(store.snapshot.value.isZoomTooWide).isTrue()
        }

        rest()

        assertThat(trails.requestedAreas.single().visibleSpan?.latitudeDelta)
            .isEqualTo(camera.currentCommunityRegion().latitudeDelta)
    }

    @Test
    fun aMapThatKeepsFollowingTheHikerStillSearches() {
        openZoomedOut()
        repeat(4) { step ->
            moveTo(zoom = 12.5, at = GeoCoordinate(center.latitude + step / 1_000.0, center.longitude))
            scope.advanceTimeBy(CommunitySessionStore.ZOOM_REST_MILLIS / 2)
            scope.runCurrent()
        }

        assertThat(trails.requestedAreas).hasSize(1)
    }

    @Test
    fun aFailedSearchIsUsedUpTooAndLeavesItsOutageToTryAgain() {
        for (outage in listOf(CuratedTrailOutage.OFFLINE, CuratedTrailOutage.DATA_SAVER)) {
            trails.requestedAreas.clear()
            trails.trailsOutcome = CuratedTrailOutcome.Failed(outage)
            openZoomedOut()
            moveTo(zoom = 12.5)
            rest()
            assertThat(store.snapshot.value.phase).isEqualTo(CommunityBrowsePhase.FAILED)
            assertThat(store.snapshot.value.failureOutage).isEqualTo(outage)

            moveTo(zoom = 5.0)
            rest()
            moveTo(zoom = 12.5)
            rest()
            assertThat(trails.requestedAreas).hasSize(1)
            store.stopBrowsing()
        }
    }

    /** A rotation, a resize or a return from another screen opens the list again. */
    @Test
    fun openingTheListAgainWhileTheSearchIsOwedStillSearchesOnce() {
        openZoomedOut()
        store.startBrowsing()
        scope.runCurrent()
        moveTo(zoom = 12.5)
        scope.advanceTimeBy(CommunitySessionStore.ZOOM_REST_MILLIS / 2)
        store.startBrowsing()
        rest()

        assertThat(trails.requestedAreas).hasSize(1)
        assertThat(store.snapshot.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
    }

    @Test
    fun closingAndOpeningAgainWhileTheZoomRestsSearchesOnce() {
        openZoomedOut()
        moveTo(zoom = 12.5)
        scope.advanceTimeBy(CommunitySessionStore.ZOOM_REST_MILLIS / 2)
        store.stopBrowsing()
        store.startBrowsing()
        rest()

        assertThat(trails.requestedAreas).hasSize(1)
    }

    @Test
    fun closingTheListWithdrawsTheSearchEvenWhileTheZoomRests() {
        openZoomedOut()
        moveTo(zoom = 12.5)
        scope.advanceTimeBy(CommunitySessionStore.ZOOM_REST_MILLIS / 2)
        store.stopBrowsing()
        rest()

        assertThat(trails.requestedAreas).isEmpty()
    }

    @Test
    fun trailsNearbyOnAPlaceUsesTheSearchUp() {
        openZoomedOut()
        store.searchAround(center)
        scope.runCurrent()
        moveTo(zoom = 12.5)
        rest()

        assertThat(trails.requestedAreas).hasSize(1)
    }

    @Test
    fun anAreaAlreadyAnsweredOwesNothing() {
        moveTo(zoom = 12.5)
        store.startBrowsing()
        scope.runCurrent()
        store.stopBrowsing()

        openZoomedOut()
        moveTo(zoom = 12.5)
        rest()

        assertThat(trails.requestedAreas).hasSize(1)
    }

    /** The store watches the zoom by itself: no list and no view model is here to do it. */
    @Test
    fun zoomingOutAndInAgainOverAnAnsweredAreaIsSaidWithNoScreenOpen() {
        moveTo(zoom = 12.5)
        store.startBrowsing()
        scope.runCurrent()
        assertThat(store.snapshot.value.isZoomTooWide).isFalse()

        repeat(2) {
            moveTo(zoom = 5.0)
            assertThat(store.snapshot.value.isZoomTooWide).isTrue()
            moveTo(zoom = 12.5)
            assertThat(store.snapshot.value.isZoomTooWide).isFalse()
        }

        assertThat(trails.requestedAreas).hasSize(1)
    }

    private fun openZoomedOut() {
        moveTo(zoom = 5.0)
        store.startBrowsing()
        scope.runCurrent()
    }

    private fun moveTo(zoom: Double, at: GeoCoordinate = center) {
        camera.update(MapCameraState(center = at, zoom = zoom))
        scope.runCurrent()
    }

    private fun rest() {
        scope.advanceTimeBy(CommunitySessionStore.ZOOM_REST_MILLIS + 1)
        scope.runCurrent()
    }

    private object NoNames : StopPlaceSearchSource {
        override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer =
            TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)

        override suspend fun reverseName(coordinate: GeoCoordinate): String? = null

        override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = null
    }
}
