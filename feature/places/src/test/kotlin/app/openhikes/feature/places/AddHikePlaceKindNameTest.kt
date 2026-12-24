package app.openhikes.feature.places

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewmodel.compose.viewModel
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A place the hiker gives no name goes by its kind. *Add Place* fills that word in in the phone's
 * language and stores no name, so the place is not called "Viewpoint" in every language.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-w411dp-h891dp")
class AddHikePlaceKindNameTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val added = mutableListOf<String>()
    private val savedState = ScreenSavedState()
    private val overlayState = TrailPlacesOverlayState()
    private lateinit var stagingDir: File
    private var processes = 1
    private lateinit var form: AddHikePlaceViewModel
    private lateinit var claims: MapClaimCoordinator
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

    @Before
    fun setUp() {
        stagingDir = tempFolder.newFolder("staged_place_photos")
        showRoute()
    }

    @After
    fun tearDown() {
        cleanupScope.cancel()
    }

    @Test
    fun anUntouchedNameIsTheKindInThePhonesLanguageAndIsNotStored() {
        assertFormSays("Aussichtspunkt")

        changeLanguageTo("fr")
        assertFormSays("Point de vue")

        chooseKind("Eau")
        assertFormSays("Eau")
        val place = add()
        assertThat(place.name).isEmpty()
        assertThat(place.symbolKind).isEqualTo(TrailPlaceSymbol.WATER)
    }

    @Test
    fun aTypedNameStaysThroughAChangeOfKindAndLanguageAndIsStored() {
        type("Windy Col")

        changeLanguageTo("fr")
        chooseKind("Sommet")

        assertFormSays("Windy Col")
        assertThat(add().name).isEqualTo("Windy Col")
    }

    @Test
    fun aTypedNameThatIsTheKindsWordInTheNextLanguageIsStored() {
        chooseKind("Wasser")
        type("Eau")

        changeLanguageTo("fr")

        assertFormSays("Eau")
        assertThat(add().name).isEqualTo("Eau")
    }

    @Test
    fun aTypedNameThatIsTheKindsWordInTheNextLanguageStaysWithAnotherKind() {
        chooseKind("Wasser")
        type("Eau")

        changeLanguageTo("fr")
        chooseKind("Sommet")

        assertFormSays("Eau")
        assertThat(add().name).isEqualTo("Eau")
    }

    @Test
    fun theKindsOwnWordTypedByHandIsNoNameAndKeepsItsLastSpaceWhileTyping() {
        type("Aussicht")
        type("Aussichtspunkt ")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME).assertTextContains("Aussichtspunkt ")

        changeLanguageTo("fr")

        assertFormSays("Point de vue")
        assertThat(add().name).isEmpty()
    }

    @Test
    fun aTypedNameAndItsKindOutliveTheProcess() {
        chooseKind("Wasser")
        type("Eau")

        endProcess()
        changeLanguageTo("fr")

        assertFormSays("Eau")
        val place = add()
        assertThat(place.name).isEqualTo("Eau")
        assertThat(place.symbolKind).isEqualTo(TrailPlaceSymbol.WATER)
    }

    @Test
    fun anUntouchedNameStillFollowsTheKindAfterTheProcessEnded() {
        chooseKind("Wasser")

        endProcess()
        assertFormSays("Wasser")
        chooseKind("Gipfel")

        assertFormSays("Gipfel")
        assertThat(add().name).isEmpty()
    }

    @Test
    fun theWholeFormOutlivesTheProcess() {
        chooseKind("Wasser")
        type("Kalte Quelle")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NOTE)
            .performScrollTo()
            .performTextReplacement("Hinter der Hütte")
        composeRule.runOnUiThread {
            claims.consumeCameraCommand(requireNotNull(claims.pendingCameraCommand.value).id)
            requireNotNull(overlayState.claims.value.values.last().handler).onPlacementCoordinateChanged(PANNED)
            form.onStageCameraPhoto(JPEG, capturedAtEpochMillis = 30_000L)
        }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            shadowOf(Looper.getMainLooper()).idle()
            form.uiState.value.let { it.stagedPhotos.size == 1 && !it.isStagingPhoto }
        }

        endProcess()

        assertFormSays("Kalte Quelle")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NOTE).assertTextContains("Hinter der Hütte")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_COORDINATES)
            .assertTextContains("47,72120° N, 12,82950° O")
        assertThat(
            composeRule.onAllNodesWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_REMOVE_PHOTO).fetchSemanticsNodes()
        ).hasSize(1)
        val place = add()
        assertThat(place.name).isEqualTo("Kalte Quelle")
        assertThat(place.note).isEqualTo("Hinter der Hütte")
        assertThat(place.coordinate).isEqualTo(PANNED)
        assertThat(runBlocking { repo.observeHike(HIKE_ID).first() }?.photos?.single()?.placeId).isEqualTo(place.id)
    }

    private fun type(name: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME).performTextReplacement(name)
    }

    private fun assertFormSays(name: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_TITLE).assertTextEquals(name)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME).assertTextContains(name)
    }

    private fun chooseKind(label: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_KIND_PICKER).performScrollTo().performClick()
        composeRule.onNodeWithText(label).performClick()
    }

    private fun add(): TrailPoint {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            shadowOf(Looper.getMainLooper()).idle()
            added.isNotEmpty()
        }
        return runBlocking { requireNotNull(repo.observeHike(HIKE_ID).first()) }.places.single()
    }

    /** Android recreates the activity in the new language, and the form's ViewModel outlives it. */
    private fun changeLanguageTo(language: String) {
        RuntimeEnvironment.setQualifiers("+$language")
        composeRule.activityRule.scenario.recreate()
        showRoute()
    }

    /** Opens the form again with a new ViewModel, given only what Android saves for the old one. */
    private fun endProcess() {
        composeRule.waitForIdle()
        savedState.save()
        savedState.restart()
        processes++
        showRoute()
    }

    private fun showRoute() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                AddHikePlaceRoute(
                    hikeId = HIKE_ID,
                    initialLatitude = INITIAL.latitude,
                    initialLongitude = INITIAL.longitude,
                    onAdded = { added += it },
                    onCancel = {},
                    viewModel = viewModel(key = "process-$processes") { createViewModel().also { form = it } }
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun createViewModel() = AddHikePlaceViewModel(
        rawHikeId = HIKE_ID.value,
        initialLatitude = INITIAL.latitude,
        initialLongitude = INITIAL.longitude,
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        mapClaimCoordinator = MapClaimCoordinator().also { claims = it },
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = overlayState,
        photoCaptureController = PhotoCaptureController(),
        stagedPlacePhotoStore = DiskStagedPlacePhotoStore(
            rootDir = stagingDir,
            photoFileIo = FakePhotoFileIo(),
            cleanupScope = cleanupScope,
            ioDispatcher = Dispatchers.Main,
            defaultDispatcher = Dispatchers.Main,
            previewRenderer = { null }
        ),
        savedState = savedState.handle
    )

    private companion object {
        val HIKE_ID = HikeId("h-kind-name")
        val INITIAL = GeoCoordinate(47.7185, 12.8318)
        val PANNED = GeoCoordinate(47.7212, 12.8295)
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01)
        const val TIMEOUT_MILLIS = 5_000L
    }
}
