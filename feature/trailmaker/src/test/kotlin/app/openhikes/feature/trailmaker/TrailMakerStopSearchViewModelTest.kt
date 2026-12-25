package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where Trail Maker's stop search looks first, and what it says when it has no place to show. */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerStopSearchViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val camera = MapCameraTracker()
    private val source = FakeStopPlaceSearchSource()
    private val locationFeed = FakeLocationFeed()
    private val hut = TrailStopSearchResult(
        id = "hut",
        name = "Alpine Hut",
        subtitle = "Bavaria, Germany",
        coordinate = GeoCoordinate(47.7200, 12.8200)
    )

    @Test
    fun theSearchLooksFirstWhereTheMapIsAsItGoesOutAndNotAgainWhenTheMapMoves() = runTest(testDispatcher) {
        showMapAt(GeoCoordinate(47.5, 19.0))
        val viewModel = openStopSearch()

        viewModel.onAction(TrailMakerAction.UpdateSearchQuery("Hut"))
        runCurrent()
        showMapAt(GeoCoordinate(47.7, 12.8))
        val showing = camera.currentCommunityRegionOrNull()
        advanceUntilIdle()
        assertThat(showing).isNotNull()
        assertThat(source.searchesAsked).containsExactly("Hut" to showing)

        val answered = viewModel.stopSearch.value
        showMapAt(GeoCoordinate(46.0, 7.0))
        advanceUntilIdle()
        assertThat(source.searchesAsked).hasSize(1)
        assertThat(viewModel.stopSearch.value).isSameInstanceAs(answered)
    }

    @Test
    fun aMapThatHasShownNothingYetPrefersNoArea() = runTest(testDispatcher) {
        val viewModel = openStopSearch()

        viewModel.onAction(TrailMakerAction.UpdateSearchQuery("Hut"))
        advanceUntilIdle()

        assertThat(source.searchesAsked).containsExactly("Hut" to null)
    }

    @Test
    fun aSearchNobodyAnsweredSaysWhyAndTheNextOneStartsClean() = runTest(testDispatcher) {
        val viewModel = openStopSearch()

        MapSearchFailureReason.entries.forEachIndexed { index, reason ->
            source.searchAnswer = { TrailStopSearchAnswer.Failed(reason) }
            viewModel.onAction(TrailMakerAction.UpdateSearchQuery("Hut $index"))
            assertThat(viewModel.stopSearch.value?.failure).isNull()
            advanceUntilIdle()
            assertThat(viewModel.stopSearch.value?.failure).isEqualTo(reason)
            assertThat(viewModel.stopSearch.value?.isSearching).isFalse()
        }

        source.searchAnswer = { TrailStopSearchAnswer.Found(listOf(hut)) }
        viewModel.onAction(TrailMakerAction.UpdateSearchQuery("Hut"))
        advanceUntilIdle()
        assertThat(viewModel.stopSearch.value?.results).containsExactly(hut)
        assertThat(viewModel.stopSearch.value?.failure).isNull()
    }

    @Test
    fun aLateAnswerNeverReplacesWhatTheHikerTypedSince() = runTest(testDispatcher) {
        val held = CompletableDeferred<TrailStopSearchAnswer>()
        // Android cannot call a geocoder request back, so its answer may still arrive.
        source.searchAnswer = { query ->
            if (query == "Hut") {
                withContext(NonCancellable) { held.await() }
            } else {
                TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)
            }
        }
        val viewModel = openStopSearch()
        viewModel.onAction(TrailMakerAction.UpdateSearchQuery("Hut"))
        advanceTimeBy(DEBOUNCE_PASSED_MILLIS)
        viewModel.onAction(TrailMakerAction.UpdateSearchQuery("Lake"))
        advanceUntilIdle()

        held.complete(TrailStopSearchAnswer.Found(listOf(hut)))
        advanceUntilIdle()
        assertThat(viewModel.stopSearch.value?.results).isEmpty()
        assertThat(viewModel.stopSearch.value?.failure).isEqualTo(MapSearchFailureReason.NO_RESULTS)
    }

    @Test
    fun closingTheSheetCancelsTheSearchUnderWayAndItsLateAnswerLeavesItClosed() = runTest(testDispatcher) {
        val held = CompletableDeferred<TrailStopSearchAnswer>()
        var underWay: Job? = null
        source.searchAnswer = {
            underWay = currentCoroutineContext().job
            withContext(NonCancellable) { held.await() }
        }
        val viewModel = openStopSearch()
        viewModel.onAction(TrailMakerAction.UpdateSearchQuery("Hut"))
        advanceTimeBy(DEBOUNCE_PASSED_MILLIS)
        val search = requireNotNull(underWay)
        assertThat(search.isCancelled).isFalse()

        viewModel.onAction(TrailMakerAction.CloseStopSearch)
        assertThat(search.isCancelled).isTrue()

        held.complete(TrailStopSearchAnswer.Found(listOf(hut)))
        advanceUntilIdle()
        assertThat(viewModel.stopSearch.value).isNull()
    }

    /** The app was closed with the search open, and an arrival at the armed trail is being confirmed. */
    @Test
    fun aFixThatHasToStayOnThePhoneIsNotWhereMyLocationIs() = runTest(testDispatcher) {
        val viewModel = openStopSearch()

        locationFeed.fixesAreKeptOnPhone = true
        locationFeed.emitFix(fixAt(CHECKED))
        advanceUntilIdle()
        assertThat(viewModel.stopSearch.value?.myLocationAvailable).isFalse()
        viewModel.onAction(TrailMakerAction.PickMyLocation)
        advanceUntilIdle()
        assertThat(viewModel.stopSearch.value).isNotNull()

        // Back in the app, the next fix is one it may use.
        locationFeed.fixesAreKeptOnPhone = false
        locationFeed.emitFix(fixAt(hut.coordinate))
        advanceUntilIdle()
        assertThat(viewModel.stopSearch.value?.myLocationAvailable).isTrue()
    }

    private fun fixAt(coordinate: GeoCoordinate) = LocationFix(
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        timestampEpochMillis = 1_780_000_005_000L,
        horizontalAccuracyMeters = 5.0
    )

    private fun showMapAt(center: GeoCoordinate) = camera.update(MapCameraState(center = center, zoom = 12.0))

    private fun TestScope.openStopSearch(): TrailMakerViewModel {
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = FakeTrailDraftRepository(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = FakeTrailLegRouter(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = source,
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = locationFeed,
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = TrailDraftOverlayState(),
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = TrailMakerPlaceSources(
                trailPointSource = FakeTrailPointSource(isAvailable = false),
                overlayState = TrailPlacesOverlayState(),
                cameraTracker = camera,
                commonsPhotoSource = FakeCommonsPhotoSource().apply { searchesAreas = false },
                photoStaging = TemporaryPhotoStaging()
            ),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        viewModel.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.Start)))
        advanceUntilIdle()
        return viewModel
    }

    private companion object {
        const val DEBOUNCE_PASSED_MILLIS = 300L
        val CHECKED = GeoCoordinate(47.7215, 12.825)
    }
}
