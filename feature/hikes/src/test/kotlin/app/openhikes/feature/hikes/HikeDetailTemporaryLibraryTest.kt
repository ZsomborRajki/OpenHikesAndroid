package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** A hike opened from a widget or a shortcut on a launch that could not open the saved hikes. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailTemporaryLibraryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hike = Hike(id = HikeId("h1"), title = "Thumsee Loop", distanceMeters = 1500.0, dateEpochMillis = 0L)

    @Test
    fun aHikeTheStandInLacksIsNotCalledGone() = runTest {
        val viewModel = createViewModel(LibraryStorage { LibraryStorageState.TEMPORARY })

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.isLoaded).isTrue()
            assertThat(state.hike).isNull()
            assertThat(state.isLibraryUnavailable).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aHikeTheOpenLibraryLacksIsGone() = runTest {
        val viewModel = createViewModel(LibraryStorage.Durable)

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.isLoaded).isTrue()
            assertThat(state.hike).isNull()
            assertThat(state.isLibraryUnavailable).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun nothingIsSaidUntilTheLibraryWasTried() = runTest {
        val opening = CompletableDeferred<LibraryStorageState>()
        val viewModel = createViewModel(LibraryStorage { opening.await() }, hikes = listOf(hike))

        viewModel.uiState.test {
            advanceUntilIdle()
            val early = expectMostRecentItem()
            assertThat(early.isLoaded).isFalse()
            assertThat(early.isLibraryUnavailable).isFalse()

            opening.complete(LibraryStorageState.DURABLE)
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.hike).isEqualTo(hike)
            assertThat(opened.isLibraryUnavailable).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(storage: LibraryStorage, hikes: List<Hike> = emptyList()) = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        keptTileStore = FakeKeptTileStore(),
        appReviewPrompt = FakeAppReviewPrompt(),
        hikeRepository = FakeHikeRepository(hikes),
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = FakeTrailWalkController(),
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
        watchTrailSender = FakeWatchTrailSender(),
        libraryStorage = storage
    )
}
