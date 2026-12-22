package app.openhikes.feature.places

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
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

/**
 * The new place follows the map's center on every frame of a pan. Only its coordinates are drawn
 * from that, so the form's other parts and the photo launchers stay still.
 */
@RunWith(RobolectricTestRunner::class)
class AddHikePlacePanTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val overlayState = TrailPlacesOverlayState()

    @After
    fun tearDown() {
        cleanupScope.cancel()
    }

    @Test
    fun panningTheMapRunsTheCoordinatesAndNotTheFormAroundThem() {
        showAddPlace()
        composeRule.waitForIdle()
        val handler = requireNotNull(overlayState.claims.value.values.single().handler)

        val runs = ComposableRunWatch.open(PLACES_PACKAGE).use { watch ->
            composeRule.runOnUiThread { handler.onPlacementCoordinateChanged(PANNED) }
            composeRule.waitForIdle()
            watch.runs
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_COORDINATES)
            .assertTextContains("47.72120", substring = true)
        val ran = runs.map { run -> run.removePrefix(PLACES_PACKAGE).substringBefore(" (").substringBefore('.') }
        assertThat(ran.toSet())
            .containsExactly("AddPlaceLocationSection", "TrailPlaceFactsAndLocationSection", "PlaceLocationCard")
    }

    private fun showAddPlace() {
        val stagedPlacePhotoStore = DiskStagedPlacePhotoStore(
            rootDir = tempFolder.newFolder("staged_place_photos"),
            photoFileIo = FakePhotoFileIo(),
            cleanupScope = cleanupScope,
            ioDispatcher = Dispatchers.Main,
            defaultDispatcher = Dispatchers.Main
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val viewModel = viewModel {
                    AddHikePlaceViewModel(
                        rawHikeId = HIKE_ID.value,
                        initialLatitude = INITIAL.latitude,
                        initialLongitude = INITIAL.longitude,
                        hikeRepository = FakeHikeRepository(),
                        userSettingsRepository = FakeUserSettingsRepository(),
                        mapClaimCoordinator = MapClaimCoordinator(),
                        mapCameraTracker = MapCameraTracker().apply {
                            update(MapCameraState(center = INITIAL, zoom = 15.0))
                        },
                        trailPlacesOverlayState = overlayState,
                        photoCaptureController = PhotoCaptureController(),
                        stagedPlacePhotoStore = stagedPlacePhotoStore,
                        savedState = SavedStateHandle()
                    )
                }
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
    }

    private companion object {
        const val PLACES_PACKAGE = "app.openhikes.feature.places."
        val HIKE_ID = HikeId("h-pan")
        val INITIAL = GeoCoordinate(47.7185, 12.8318)
        val PANNED = GeoCoordinate(47.7212, 12.8295)
    }
}
