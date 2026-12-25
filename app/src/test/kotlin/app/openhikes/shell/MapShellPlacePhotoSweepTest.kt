package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.DiskStagedPlacePhotoStore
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
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The photos an earlier process staged for a new place are kept while Android may still bring its
 * *Add Place* form back, and go as soon as none is left to come back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapShellPlacePhotoSweepTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var photoOfAnEarlierProcess: File

    @Before
    fun setUp() {
        photoOfAnEarlierProcess = File(tempFolder.root, "staged-earlier.img").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    }

    @Test
    fun aLaunchWithNoFormToRestoreDeletesThePhotos() = runTest {
        val shell = shellViewModel()

        shell.syncBackStack(listOf(MapHomeRoute))
        advanceUntilIdle()

        assertThat(photoOfAnEarlierProcess.exists()).isFalse()
    }

    @Test
    fun aRestoredFormKeepsThePhotosUntilItIsLeftEvenUnderAnotherScreen() = runTest {
        val shell = shellViewModel()

        shell.syncBackStack(listOf(MapHomeRoute, HIKE, NEW_PLACE, WeatherDetailRoute))
        advanceUntilIdle()
        assertThat(photoOfAnEarlierProcess.exists()).isTrue()

        shell.syncBackStack(listOf(MapHomeRoute, HIKE, NEW_PLACE))
        advanceUntilIdle()
        assertThat(photoOfAnEarlierProcess.exists()).isTrue()

        shell.syncBackStack(listOf(MapHomeRoute, HIKE))
        advanceUntilIdle()
        assertThat(photoOfAnEarlierProcess.exists()).isFalse()
    }

    private fun TestScope.shellViewModel() = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = FakeHikeRepository(),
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
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt(),
        stagedPlacePhotoStore = DiskStagedPlacePhotoStore(
            rootDir = tempFolder.root,
            photoFileIo = FakePhotoFileIo(),
            cleanupScope = backgroundScope,
            ioDispatcher = mainDispatcherRule.testDispatcher
        )
    )

    private companion object {
        val HIKE = HikeDetailRoute(HikeId("h1"))
        val NEW_PLACE = AddHikePlaceRoute(HikeId("h1"), initialLatitude = 47.7185, initialLongitude = 12.8318)
    }
}
