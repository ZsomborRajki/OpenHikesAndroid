package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A launch whose library could not be opened says so once it is known, and leaves the photos on
 * disk alone: the temporary library has none, which a sweep would read as every photo orphaned.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapShellTemporaryLibraryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aTemporaryLibraryIsSaidUntilDismissedAndSweepsNoPhotos() = runTest {
        val hikes = FakeHikeRepository()
        val shell = shellViewModel(hikes) { LibraryStorageState.TEMPORARY }

        advanceUntilIdle()

        assertThat(shell.showsTemporaryLibraryNotice.value).isTrue()
        assertThat(hikes.reclaimOrphanedPhotosCalls).isEqualTo(0)

        shell.onDismissTemporaryLibraryNotice()

        assertThat(shell.showsTemporaryLibraryNotice.value).isFalse()
        assertThat(hikes.reclaimOrphanedPhotosCalls).isEqualTo(0)
    }

    @Test
    fun aLibraryOnDiskSaysNothingAndSweepsOrphanedPhotos() = runTest {
        val hikes = FakeHikeRepository()
        val shell = shellViewModel(hikes) { LibraryStorageState.DURABLE }

        advanceUntilIdle()

        assertThat(shell.showsTemporaryLibraryNotice.value).isFalse()
        assertThat(hikes.reclaimOrphanedPhotosCalls).isEqualTo(1)
    }

    private fun shellViewModel(hikes: FakeHikeRepository, libraryStorage: LibraryStorage) = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = hikes,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        recordingController = FakeRecordingController(),
        trailWalkController = FakeTrailWalkController(),
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        mapProviderKeys = MapProviderKeys.Empty,
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt(),
        libraryStorage = libraryStorage
    )
}
