package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * A hike deleted from a screen that closes before the library has answered: the hike is gone, so the
 * walk along it ends all the same, instead of going on along a trail that is no longer there.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDeletedBehindAClosedScreenTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(RouteCoordinate(47.7180, 12.8300), RouteCoordinate(47.7200, 12.8320))
    )
    private val library = FakeHikeRepository(listOf(hike))
    private val walks = FakeTrailWalkController()

    @Test
    fun theWalkEndsWhenTheHikesOwnScreenDeletedIt() = runTest {
        val screen = detailViewModel()

        assertThatTheWalkEnds(screen) { screen.onConfirmDelete {} }
    }

    @Test
    fun theWalkEndsWhenTheListOfHikesDeletedIt() = runTest {
        val list = libraryViewModel()
        val row = library.hikes.first().single()
        list.onRequestDelete(row)

        assertThatTheWalkEnds(list) { list.onConfirmDelete {} }
    }

    private suspend fun TestScope.assertThatTheWalkEnds(screen: ViewModel, confirmDelete: () -> Unit) {
        val store = ViewModelStore().apply { put("screen", screen) }
        walks.startByHand(hike.id)
        assertThat(walks.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        val reply = CompletableDeferred<Unit>().also { library.deleteReply = it }

        confirmDelete()
        advanceUntilIdle()
        assertThat(library.hikes.first()).isEmpty()
        store.clear()
        reply.complete(Unit)
        advanceUntilIdle()

        assertThat(walks.sessionState.value.isWalkActive).isFalse()
    }

    private fun libraryViewModel() = HikeLibraryViewModel(
        hikeRepository = library,
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = FakeRecordingController(),
        trailWalkController = walks,
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        mapFocusGate = MapFocusGate(),
        hikeLinks = FakeHikeLinkRepository(),
        importLandings = GpxImportLandings(),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        savedState = SavedStateHandle()
    )

    private fun detailViewModel() = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore(),
        hikeRepository = library,
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = walks,
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )
}
