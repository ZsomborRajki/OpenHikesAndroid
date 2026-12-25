package app.openhikes.feature.places

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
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

/** A place's name and note come back through the view model, and typing is faster than that. */
@RunWith(RobolectricTestRunner::class)
class PlaceFieldsTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var newPlace: AddHikePlaceViewModel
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
                    uiState = AddHikePlaceUiState(),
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
        showNewPlace()

        assertNameShows("Viewpoint")
        choose(TrailPlaceSymbol.WATER)
        assertNameShows("Water")
        choose(TrailPlaceSymbol.SHELTER)
        assertNameShows("Shelter")

        composeRule.waitForIdle()
        ComposableRunWatch.open("app.openhikes.feature.places.AddHikePlaceRoute (").use { watch ->
            " by the lake".forEach { letter -> newName().performTextInput(letter.toString()) }
            composeRule.waitForIdle()
            assertThat(watch.runs).isEmpty()
        }
        choose(TrailPlaceSymbol.WATER)

        assertNameShows("Shelter by the lake")
        assertThat(newPlace.nameDraft.value.text).isEqualTo("Shelter by the lake")
        assertThat(newPlace.nameDraft.value.isNameTyped).isTrue()
    }

    @Test
    fun anEditMadeBeforeTheNewKindIsDrawnIsKept() {
        showNewPlace()
        val typeText = newName().fetchSemanticsNode().config[SemanticsActions.SetText]

        composeRule.runOnUiThread {
            newPlace.onSymbolChange(TrailPlaceSymbol.WATER)
            typeText.action?.invoke(AnnotatedString("Viewpoin"))
            typeText.action?.invoke(AnnotatedString("Viewpoint"))
        }

        // The word of the kind before is the hiker's own once they have chosen another kind.
        assertNameShows("Viewpoint")
        choose(TrailPlaceSymbol.SHELTER)
        assertNameShows("Viewpoint")
    }

    @Test
    fun aTypedNameIsShownAgainAfterTheProcessEnded() {
        val restoration = StateRestorationTester(composeRule)
        showNewPlace(restoration::setContent)
        newName().performTextInput(" by the lake")
        choose(TrailPlaceSymbol.WATER)
        val before = newPlace

        restoration.emulateSavedInstanceStateRestore()

        assertThat(newPlace).isNotSameInstanceAs(before)
        assertNameShows("Viewpoint by the lake")
        assertThat(newPlace.nameDraft.value.text).isEqualTo("Viewpoint by the lake")
    }

    @Test
    fun aNameTheKindGaveIsShownAgainAfterTheProcessEndedAndStillFollowsTheKind() {
        val restoration = StateRestorationTester(composeRule)
        showNewPlace(restoration::setContent)
        choose(TrailPlaceSymbol.WATER)

        restoration.emulateSavedInstanceStateRestore()

        assertNameShows("Water")
        choose(TrailPlaceSymbol.SHELTER)
        assertNameShows("Shelter")
    }

    private fun newName() = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)

    private fun assertNameShows(text: String) {
        newName().assert(
            SemanticsMatcher("holds \"$text\"") { node ->
                node.config.getOrNull(SemanticsProperties.EditableText)?.text == text
            }
        )
    }

    private fun choose(kind: TrailPlaceSymbol) {
        composeRule.runOnIdle { newPlace.onSymbolChange(kind) }
        composeRule.waitForIdle()
    }

    /** Each view model, a new one after the process ended, starts from the same saved state. */
    private fun showNewPlace(setContent: (@Composable () -> Unit) -> Unit = composeRule::setContent) {
        val store = DiskStagedPlacePhotoStore(
            rootDir = tempFolder.newFolder("staged_place_photos"),
            photoFileIo = FakePhotoFileIo(),
            cleanupScope = cleanupScope,
            ioDispatcher = Dispatchers.Main,
            defaultDispatcher = Dispatchers.Main
        )
        val savedState = ScreenSavedState()
        var hasStarted = false
        setContent {
            OpenHikesTheme(dynamicColor = false) {
                newPlace = remember {
                    if (hasStarted) {
                        savedState.save()
                        savedState.restart()
                    }
                    hasStarted = true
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
                        stagedPlacePhotoStore = store,
                        savedState = savedState.handle
                    )
                }
                AddHikePlaceRoute(
                    hikeId = HikeId("h1"),
                    initialLatitude = COORDINATE.latitude,
                    initialLongitude = COORDINATE.longitude,
                    onAdded = {},
                    onCancel = {},
                    viewModel = newPlace
                )
            }
        }
        composeRule.waitForIdle()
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
