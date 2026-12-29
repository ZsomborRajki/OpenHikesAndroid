package app.openhikes.feature.places

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.data.DiskStagedPlacePhotoStore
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
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.HikePlaceDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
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

/**
 * Going back past Add Place while *Add* is still attaching photos: the form closes with its
 * ViewModel, and with it a camera photo kept nowhere else, so Back and a request from outside both
 * wait until the photos are on the hike.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AddHikePlaceReturnTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val attachment = CompletableDeferred<Unit>()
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
    ).apply { photoSaveGate = attachment }
    private val form = AddHikePlaceRoute(HIKE_ID, INITIAL.latitude, INITIAL.longitude)
    private val backStack = NavBackStack<NavKey>(MapHomeRoute, RecordingRoute, form)
    private val navigator = OpenHikesNavigator(backStack)
    private lateinit var store: DiskStagedPlacePhotoStore
    private lateinit var viewModel: AddHikePlaceViewModel

    @Before
    fun setUp() {
        store = DiskStagedPlacePhotoStore(
            rootDir = tempFolder.newFolder("staged_place_photos"),
            photoFileIo = FakePhotoFileIo(),
            cleanupScope = cleanupScope,
            ioDispatcher = Dispatchers.Main,
            defaultDispatcher = Dispatchers.Main,
            previewRenderer = { null }
        )
        showBackStack()
        composeRule.waitForIdle()
    }

    @Test
    fun aCleanFormDoesNotHoldTheRequest() {
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Discard unsaved changes?").assertDoesNotExist()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
    }

    @Test
    fun aStagedPhotoNeedsConfirmationBeforeFollowingAnOutsideRequest() {
        stagePhoto()
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        composeRule.onNodeWithText("Keep editing").performClick()
        composeRule.runOnIdle {
            assertThat(viewModel.uiState.value.stagedPhotos).hasSize(1)
            assertThat(navigator.backRequestedOn).isNull()
            navigator.returnTo(RecordingRoute)
        }
        composeRule.onNodeWithText("Discard").performClick()
        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
    }

    private fun stagePhoto() {
        composeRule.runOnUiThread {
            viewModel.onStageCameraPhoto(byteArrayOf(1, 2, 3), capturedAtEpochMillis = 30_000L)
        }
        waitUntilShown { viewModel.uiState.value.let { it.stagedPhotos.size == 1 && !it.isStagingPhoto } }
    }

    private fun startAttachment() {
        stagePhoto()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD).performClick()
        waitUntilShown { viewModel.uiState.value.isSaving }
    }

    @After
    fun tearDown() {
        cleanupScope.cancel()
    }

    @Test
    fun attachingLocksTheFormUntilTheHikerCanCorrectAndRetryAFailedAttachment() {
        startAttachment()
        val controls = listOf(
            OpenHikesTestTags.HIKE_PLACE_ADDER_NAME,
            OpenHikesTestTags.HIKE_PLACE_ADDER_NOTE,
            OpenHikesTestTags.TRAIL_PLACE_KIND_PICKER,
            OpenHikesTestTags.HIKE_PLACE_ADDER_CAMERA,
            OpenHikesTestTags.HIKE_PLACE_ADDER_LIBRARY,
            OpenHikesTestTags.HIKE_PLACE_ADDER_REMOVE_PHOTO
        )
        controls.forEach { composeRule.onNodeWithTag(it).assertIsNotEnabled() }

        repo.nextPhotoSaveFailure = IOException("Disk full")
        attachment.complete(Unit)
        waitUntilShown { viewModel.uiState.value.photoAttachFailureCount == 1 }
        composeRule.runOnIdle { viewModel.onDismissPhotoAttachError() }
        controls.forEach { composeRule.onNodeWithTag(it).assertIsEnabled() }
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME).performTextReplacement("Windy Col")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD).performClick()

        waitUntilShown { backStack.lastOrNull() is HikePlaceDetailRoute }
        val hike = savedHike()
        assertThat(hike.places.single().name).isEqualTo("Windy Col")
        assertThat(hike.photos.single().placeId).isEqualTo(hike.places.single().id)
    }

    @Test
    fun aRequestForTheRecordingWaitsForThePhotosAndIsThenCarriedOut() {
        startAttachment()
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute, form).inOrder()

        attachment.complete(Unit)

        waitUntilShown { backStack.lastOrNull() == RecordingRoute }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        val hike = savedHike()
        assertThat(hike.photos.single().placeId).isEqualTo(hike.places.single().id)
    }

    @Test
    fun theSummaryOfAWalkEndedMeanwhileWaitsUnderTheFormForThePhotos() {
        startAttachment()
        val summary = WalkSummaryRoute(HIKE_ID, "walk")
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute, next = summary) }
        composeRule.waitForIdle()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute, summary, form).inOrder()

        attachment.complete(Unit)

        waitUntilShown { backStack.lastOrNull() == summary }
        composeRule.onNodeWithText("Summary").assertIsDisplayed()
        assertThat(savedHike().photos).hasSize(1)
    }

    @Test
    fun backAloneWaitsForThePhotosAndThenTheNewPlaceOpens() {
        startAttachment()
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertThat(backStack.lastOrNull()).isEqualTo(form)

        attachment.complete(Unit)

        waitUntilShown { backStack.lastOrNull() is HikePlaceDetailRoute }
        assertThat(savedHike().photos).hasSize(1)
    }

    @Test
    fun aPhotoThatCouldNotBeAttachedKeepsTheFormAndItsQuestion() {
        startAttachment()
        repo.nextPhotoSaveFailure = IOException("Disk full")
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }

        attachment.complete(Unit)

        val tryAgain = composeRule.activity.getString(R.string.places_action_try_again)
        waitUntilShown { viewModel.uiState.value.photoAttachFailureCount == 1 }
        composeRule.waitForIdle()
        assertThat(backStack.lastOrNull()).isEqualTo(form)
        assertThat(navigator.backRequestedOn).isNull()

        // A request while the question is up does not answer it for the hiker either.
        composeRule.runOnIdle { navigator.returnTo(RecordingRoute) }
        composeRule.waitForIdle()
        assertThat(backStack.lastOrNull()).isEqualTo(form)
        composeRule.onNodeWithText(tryAgain).assertIsDisplayed().performClick()
        waitUntilShown { backStack.lastOrNull() is HikePlaceDetailRoute }
        assertThat(savedHike().photos).hasSize(1)
    }

    /** Runs what the ViewModel posted to the main looper between two looks at [condition]. */
    private fun waitUntilShown(condition: () -> Boolean) = composeRule.waitUntil(TIMEOUT_MILLIS) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun savedHike(): Hike = runBlocking { requireNotNull(repo.observeHike(HIKE_ID).first()) }

    /** The back stack as the shell shows it: an entry taken off it takes its ViewModel along. */
    private fun showBackStack() {
        composeRule.setContent {
            NavDisplay(
                backStack = backStack,
                onBack = { navigator.pop() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator()
                ),
                entryProvider = entryProvider {
                    entry<MapHomeRoute> { Text("Home") }
                    entry<RecordingRoute> { Text("Recording") }
                    entry<HikePlaceDetailRoute> { Text("Place") }
                    entry<WalkSummaryRoute> { Text("Summary") }
                    entry<AddHikePlaceRoute> { route ->
                        AddHikePlaceRoute(
                            hikeId = route.hikeId,
                            initialLatitude = route.initialLatitude,
                            initialLongitude = route.initialLongitude,
                            onAdded = { placeId -> navigator.replaceTop(HikePlaceDetailRoute(route.hikeId, placeId)) },
                            onCancel = { navigator.pop() },
                            isBackRequested = navigator.backRequestedOn == route,
                            onBackRequestTaken = { navigator.onBackRequestTaken(route) },
                            viewModel = viewModel { createViewModel() }
                        )
                    }
                }
            )
        }
    }

    private fun createViewModel() = AddHikePlaceViewModel(
        rawHikeId = HIKE_ID.value,
        initialLatitude = INITIAL.latitude,
        initialLongitude = INITIAL.longitude,
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        stagedPlacePhotoStore = store,
        savedState = SavedStateHandle()
    ).also { viewModel = it }

    private companion object {
        val HIKE_ID = HikeId("h-return")
        val INITIAL = GeoCoordinate(47.7185, 12.8318)
        const val TIMEOUT_MILLIS = 5_000L
    }
}
