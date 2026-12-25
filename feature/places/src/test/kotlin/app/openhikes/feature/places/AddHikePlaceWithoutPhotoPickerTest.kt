package app.openhikes.feature.places

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** *Add Photos* in the form for a new place, on a phone where no app opens Android’s photo picker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AddHikePlaceWithoutPhotoPickerTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val photoCaptureController = PhotoCaptureController()

    @After
    fun tearDown() {
        cleanupScope.cancel()
    }

    /** *Add* waits for a pick under way, so one that never began must not hold it. */
    @Test
    fun theHikerIsToldAndThePlaceCanStillBeAdded() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).checkActivities(true)
        show()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_LIBRARY).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertThat(photoCaptureController.alert.value).isEqualTo(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD).assertIsEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_LIBRARY).assertIsEnabled()
    }

    private fun show() {
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = HIKE_ID.value,
            initialLatitude = INITIAL.latitude,
            initialLongitude = INITIAL.longitude,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = INITIAL, zoom = 15.0)) },
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = photoCaptureController,
            stagedPlacePhotoStore = DiskStagedPlacePhotoStore(
                rootDir = tempFolder.newFolder("staged_place_photos"),
                photoFileIo = FakePhotoFileIo(),
                cleanupScope = cleanupScope,
                ioDispatcher = Dispatchers.Main,
                defaultDispatcher = Dispatchers.Main
            ),
            savedState = SavedStateHandle()
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                AddHikePlaceRoute(
                    hikeId = HIKE_ID,
                    initialLatitude = INITIAL.latitude,
                    initialLongitude = INITIAL.longitude,
                    onAdded = {},
                    onCancel = {},
                    viewModel = viewModel
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        val HIKE_ID = HikeId("h-no-picker")
        val INITIAL = GeoCoordinate(47.7185, 12.8318)
    }
}
