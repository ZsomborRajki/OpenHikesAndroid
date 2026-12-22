package app.openhikes.feature.places

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewmodel.compose.viewModel
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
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

/** A place's name and note come back through the view model, and typing is faster than that. */
@RunWith(RobolectricTestRunner::class)
class PlaceFieldsTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var name by mutableStateOf("")
    private var note by mutableStateOf("")

    @After
    fun tearDown() {
        cleanupScope.cancel()
    }

    @Test
    fun aNewPlaceTypedFasterThanItComesBackKeepsEveryLetter() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                AddHikePlaceScreen(
                    uiState = AddHikePlaceUiState(name = ""),
                    coordinateProvider = { COORDINATE },
                    nameProvider = { name },
                    noteProvider = { note },
                    onNameChange = { name = it },
                    onSymbolChange = {},
                    onNoteChange = { note = it },
                    onAdd = {},
                    onCancel = {},
                    onDismissSaveRefusal = {}
                )
            }
        }

        assertKeepsEveryLetter(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME, "Boathouse")
        assertKeepsEveryLetter(OpenHikesTestTags.HIKE_PLACE_ADDER_NOTE, "Closed in winter")
        assertThat(name to note).isEqualTo("Boathouse" to "Closed in winter")
    }

    @Test
    fun anEditedPlaceTypedFasterThanItComesBackKeepsEveryLetter() {
        val place = TrailPoint(
            id = "own-1",
            hikeId = HikeId("h1"),
            coordinate = COORDINATE,
            name = "",
            symbol = TrailPlaceSymbol.SHELTER.rawValue,
            note = ""
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikePlaceDetailScreen(
                    uiState = HikePlaceDetailUiState(
                        row = TrailPlaceRow(place = place),
                        isLoaded = true,
                        isEditing = true
                    ),
                    onBack = {},
                    onShowOnMap = {},
                    onShare = {},
                    onStartEdit = {},
                    onEditNameChange = { name = it },
                    onEditSymbolChange = {},
                    onEditNoteChange = { note = it },
                    editNameProvider = { name },
                    editNoteProvider = { note },
                    onSaveEdit = {},
                    onCancelEdit = {},
                    onRequestRemove = {},
                    onConfirmRemove = {},
                    onCancelRemove = {},
                    onDismissSaveRefusal = {},
                    onOpenUrl = {}
                )
            }
        }

        assertKeepsEveryLetter(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD, "Boathouse")
        assertKeepsEveryLetter(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD, "Closed in winter")
        assertThat(name to note).isEqualTo("Boathouse" to "Closed in winter")
    }

    @Test
    fun theNameFollowsTheKindUntilTheHikerTypesTheirOwn() {
        val viewModel = showNewPlace()
        val nameField = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)

        choose(viewModel, TrailPlaceSymbol.WATER, from = "Viewpoint", to = "Water")
        nameField.assertTextContains("Water")
        choose(viewModel, TrailPlaceSymbol.SHELTER, from = "Water", to = "Shelter")
        nameField.assertTextContains("Shelter")

        nameField.performTextInput(" by the lake")
        choose(viewModel, TrailPlaceSymbol.WATER, from = "Shelter", to = "Water")

        nameField.assertTextContains("Shelter by the lake")
        assertThat(viewModel.uiState.value.name).isEqualTo("Shelter by the lake")
    }

    private fun choose(viewModel: AddHikePlaceViewModel, kind: TrailPlaceSymbol, from: String, to: String) {
        composeRule.runOnIdle { viewModel.onSymbolChange(kind, previousKindLabel = from, nextKindLabel = to) }
        composeRule.waitForIdle()
    }

    private fun showNewPlace(): AddHikePlaceViewModel {
        val store = DiskStagedPlacePhotoStore(
            rootDir = tempFolder.newFolder("staged_place_photos"),
            photoFileIo = FakePhotoFileIo(),
            cleanupScope = cleanupScope,
            ioDispatcher = Dispatchers.Main,
            defaultDispatcher = Dispatchers.Main
        )
        lateinit var shown: AddHikePlaceViewModel
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                shown = viewModel {
                    AddHikePlaceViewModel(
                        rawHikeId = "h1",
                        initialLatitude = COORDINATE.latitude,
                        initialLongitude = COORDINATE.longitude,
                        hikeRepository = FakeHikeRepository(),
                        userSettingsRepository = FakeUserSettingsRepository(),
                        mapClaimCoordinator = MapClaimCoordinator(),
                        mapCameraTracker = MapCameraTracker(),
                        trailPlacesOverlayState = TrailPlacesOverlayState(),
                        photoCaptureController = PhotoCaptureController(),
                        stagedPlacePhotoStore = store
                    )
                }
                AddHikePlaceRoute(
                    hikeId = HikeId("h1"),
                    initialLatitude = COORDINATE.latitude,
                    initialLongitude = COORDINATE.longitude,
                    onAdded = {},
                    onCancel = {},
                    viewModel = shown
                )
            }
        }
        composeRule.waitForIdle()
        return shown
    }

    private fun assertKeepsEveryLetter(fieldTag: String, text: String) {
        val field = composeRule.onNodeWithTag(fieldTag)
        text.forEach { letter -> field.performTextInput(letter.toString()) }

        field.assertTextContains(text)
    }

    private companion object {
        val COORDINATE = GeoCoordinate(47.7185, 12.8318)
    }
}
