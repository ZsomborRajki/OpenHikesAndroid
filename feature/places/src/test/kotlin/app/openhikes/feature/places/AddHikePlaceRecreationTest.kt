package app.openhikes.feature.places

import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Rotating the phone with photos staged on Add Place recreates the activity: the draft's photos,
 * typed name and pin must come back as they were, and *Add* must still save every photo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddHikePlaceRecreationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    // Robolectric's native graphics must stay on its main thread, so the store's work runs there too.
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val photoFileIo = FakePhotoFileIo()
    private val overlayState = TrailPlacesOverlayState()
    private val created = mutableListOf<AddHikePlaceViewModel>()
    private val added = mutableListOf<String>()
    private val repo = FakeHikeRepository(
        listOf(
            Hike(
                id = HIKE_ID,
                title = "Ridge Loop",
                distanceMeters = 1_000.0,
                dateEpochMillis = 10_000L,
                route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7220, 12.8290))
            )
        )
    )
    private lateinit var stagingDir: File
    private lateinit var store: DiskStagedPlacePhotoStore

    @Before
    fun setUp() {
        stagingDir = tempFolder.newFolder("staged_place_photos")
        store = DiskStagedPlacePhotoStore(
            rootDir = stagingDir,
            photoFileIo = photoFileIo,
            cleanupScope = cleanupScope,
            ioDispatcher = Dispatchers.Main,
            defaultDispatcher = Dispatchers.Main
        )
    }

    @After
    fun tearDown() {
        cleanupScope.cancel()
    }

    @Test
    fun stagedPhotosNameAndPinSurviveActivityRecreationAndStillSave() {
        val jpeg = seedJpeg()
        val uris = (0 until 2).map { index ->
            val source = File(tempFolder.root, "seed-$index.jpg").apply { writeBytes(jpeg) }
            "content://media/picker/0/recreate/media/$index".also { uri ->
                photoFileIo.registerPickedFile(uri, source, "media:${2_000 + index}")
            }
        }

        showRoute()
        composeRule.waitForIdle()
        val viewModel = created.single()
        composeRule.runOnUiThread {
            viewModel.onStageLibraryPhotos(uris)
            viewModel.onStageCameraPhoto(jpeg, capturedAtEpochMillis = 30_000L)
        }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            idleMainLooper()
            viewModel.uiState.value.let { it.stagedPhotos.size == STAGED_COUNT && !it.isStagingPhoto }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME).performTextReplacement("Windy Col")
        composeRule.runOnUiThread {
            requireNotNull(overlayState.claims.value.values.single().handler).onPlacementCoordinateChanged(PANNED)
        }
        composeRule.waitForIdle()
        val stagedBefore = viewModel.uiState.value.stagedPhotos

        composeRule.activityRule.scenario.recreate()
        showRoute()
        composeRule.waitForIdle()

        assertThat(created).containsExactly(viewModel)
        assertThat(viewModel.uiState.value.stagedPhotos).isEqualTo(stagedBefore)
        assertThat(stagedBefore.all { it.previewBytes != null }).isTrue()
        stagedBefore.forEach { assertThat(store.fileForId(it.id).exists()).isTrue() }
        assertThat(
            composeRule.onAllNodesWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_REMOVE_PHOTO).fetchSemanticsNodes()
        ).hasSize(STAGED_COUNT)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME).assertTextContains("Windy Col")
        assertThat(overlayState.claims.value.values.single().overlay.showCenterPlacementPin).isTrue()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_COORDINATES)
            .assertTextContains("47.72120° N, 12.82950° E")

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            idleMainLooper()
            added.isNotEmpty()
        }

        val hike = runBlocking { requireNotNull(repo.observeHike(HIKE_ID).first()) }
        val place = hike.places.single()
        assertThat(place.id).isEqualTo(added.single())
        assertThat(place.name).isEqualTo("Windy Col")
        assertThat(place.coordinate).isEqualTo(PANNED)
        assertThat(hike.photos.filter { it.placeId == place.id }).hasSize(STAGED_COUNT)
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            idleMainLooper()
            stagingDir.listFiles().orEmpty().isEmpty()
        }
    }

    /** Sets the Add Place route as the activity's content, as the app's entry does after each recreation. */
    private fun showRoute() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val viewModel = viewModel {
                    AddHikePlaceViewModel(
                        rawHikeId = HIKE_ID.value,
                        initialLatitude = INITIAL.latitude,
                        initialLongitude = INITIAL.longitude,
                        hikeRepository = repo,
                        userSettingsRepository = FakeUserSettingsRepository(),
                        mapClaimCoordinator = MapClaimCoordinator(),
                        mapCameraTracker = MapCameraTracker().apply {
                            update(MapCameraState(center = INITIAL, zoom = 15.0))
                        },
                        trailPlacesOverlayState = overlayState,
                        photoCaptureController = PhotoCaptureController(),
                        stagedPlacePhotoStore = store,
                        savedState = SavedStateHandle()
                    ).also(created::add)
                }
                AddHikePlaceRoute(
                    hikeId = HIKE_ID,
                    initialLatitude = INITIAL.latitude,
                    initialLongitude = INITIAL.longitude,
                    onAdded = { added += it },
                    onCancel = {},
                    viewModel = viewModel
                )
            }
        }
    }

    private fun idleMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun seedJpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(SEED_WIDTH_PX, SEED_HEIGHT_PX, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(SEED_COLOR)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            .toByteArray()
            .also { bitmap.recycle() }
    }

    private companion object {
        val HIKE_ID = HikeId("h-recreate")
        val INITIAL = GeoCoordinate(47.7185, 12.8318)
        val PANNED = GeoCoordinate(47.7212, 12.8295)
        const val STAGED_COUNT = 3
        const val SEED_WIDTH_PX = 1_600
        const val SEED_HEIGHT_PX = 1_200
        const val SEED_COLOR = -0xa97f3b
        const val JPEG_QUALITY = 90
        const val TIMEOUT_MILLIS = 10_000L
    }
}
