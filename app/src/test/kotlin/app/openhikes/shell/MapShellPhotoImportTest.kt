package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.SeededPhotoGenerator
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
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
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
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.OpenHikesRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The shell tells the photo import which screens are open: going back to the map ends one under way. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapShellPhotoImportTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val photoController = PhotoCaptureController()

    @Test
    fun goingBackToTheMapStopsAnImportAtThePhotoItHasReached() = runTest {
        assertThat(photosImportedWhenTheScreensChangeTo(listOf(MapHomeRoute))).isEqualTo(1)
        assertThat(photoController.isBusy.value).isFalse()
    }

    @Test
    fun anImportGoesOnWhileItsHikeIsStillOpen() = runTest {
        val screens = listOf(MapHomeRoute, HikeDetailRoute(HIKE))

        assertThat(photosImportedWhenTheScreensChangeTo(screens)).isEqualTo(3)
        assertThat(photoController.isBusy.value).isFalse()
    }

    /** Picks three photos in the shell, whose open screens change as the second is about to be read. */
    private suspend fun TestScope.photosImportedWhenTheScreensChangeTo(screens: List<OpenHikesRoute>): Int {
        val hike = Hike(id = HIKE, title = "Ridge Trail", distanceMeters = 500.0, dateEpochMillis = 10_000L)
        val photos = FakeHikeRepository(listOf(hike))
        val uris = List(3) { "content://picker/$it" }
        uris.forEachIndexed { index, uri ->
            photos.registerPickedPhotoUriForTest(uri, SeededPhotoGenerator.generateJpeg(index + 1), "asset-$index")
        }
        lateinit var shell: MapShellViewModel
        val repository = object : HikeRepository by photos {
            override suspend fun addPickedPhotoUris(
                hikeId: HikeId,
                uriStrings: List<String>,
                placeId: String?,
                fallbackCoordinate: suspend () -> GeoCoordinate?,
                shouldContinue: () -> Boolean
            ): List<Result<HikePhoto>> {
                var photosAskedAbout = 0
                return photos.addPickedPhotoUris(hikeId, uriStrings, placeId, fallbackCoordinate) {
                    if (photosAskedAbout++ == 1) shell.syncBackStack(screens)
                    shouldContinue()
                }
            }
        }
        shell = shellViewModel(repository)

        shell.createPhotoCaptureCallbacks().onLibraryPhotosPicked(HIKE, null, uris)
        advanceUntilIdle()
        return photos.observeHike(HIKE).first()!!.photos.size
    }

    private fun shellViewModel(hikeRepository: HikeRepository) = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = hikeRepository,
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
        photoCaptureController = photoController,
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt()
    )

    private companion object {
        val HIKE = HikeId("hike-import")
    }
}
