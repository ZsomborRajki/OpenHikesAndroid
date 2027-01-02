package app.openhikes.feature.places

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The kinds of place at 200% text on a phone held sideways, where they do not fit at once: each can
 * be picked, whether the place is new or being edited, and TalkBack says which one it is now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w800dp-h400dp-land", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailPlaceKindPickerTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val picked = mutableListOf<TrailPlaceSymbol?>()
    private var kind by mutableStateOf<TrailPlaceSymbol?>(TrailPlaceSymbol.VIEWPOINT)

    @Test
    fun aNewPlaceCanBeWater() {
        showNewPlace()
        openKinds()

        assertWaterCanBePicked()
    }

    @Test
    fun anEditedPlaceCanBecomeWater() {
        showEditedPlace()
        openKinds()

        assertWaterCanBePicked()
    }

    @Test
    fun everyKindIsARadioButtonThatSaysItsNameAndWhetherItIsChosen() {
        showNewPlace()
        openKinds()

        KINDS.forEach { label ->
            val row = kindRow(label)
                .assertTextEquals(label)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assertHeightIsAtLeast(MIN_TOUCH_TARGET)
            if (label == "Viewpoint") row.assertIsSelected() else row.assertIsNotSelected()
            row.onParent().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        }
    }

    @Test
    fun theCurrentKindIsOnScreenWhenTheKindsOpen() {
        kind = TrailPlaceSymbol.WATER
        showNewPlace()
        openKinds()

        val water = kindRow("Water").assertIsDisplayed().assertIsSelected()
        assertThat(water.getBoundsInRoot()).isEqualTo(water.getUnclippedBoundsInRoot())
        kindRow("None").assertIsNotDisplayed()
    }

    @Test
    fun turningThePhoneKeepsTheKindsOfANewPlaceOpen() {
        assertKindsStayOpenWhenThePhoneTurns(::showNewPlace)
    }

    @Test
    fun turningThePhoneKeepsTheKindsOfAnEditedPlaceOpen() {
        assertKindsStayOpenWhenThePhoneTurns(::showEditedPlace)
    }

    /** The edit itself ends with the process, so the next one must not start with the kinds open. */
    @Test
    fun kindsLeftOpenAreClosedInTheNextProcess() {
        val process = StateRestorationTester(composeRule)
        process.setContent {
            var isEditing by remember { mutableStateOf(false) }
            EditedPlace(isEditing = isEditing, onStartEdit = { isEditing = true })
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT).performClick()
        openKinds()

        process.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT).performClick()

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_KIND_PICKER).assertExists()
        kindRow("Water").assertDoesNotExist()
    }

    private fun assertKindsStayOpenWhenThePhoneTurns(showPlace: () -> Unit) {
        turnPhone("w400dp-h800dp-port")
        showPlace()
        openKinds()

        turnPhone("w800dp-h400dp-land")
        showPlace()

        assertWaterCanBePicked()
    }

    private fun turnPhone(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        composeRule.activityRule.scenario.recreate()
    }

    private fun assertWaterCanBePicked() {
        val water = kindRow("Water").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(MIN_TOUCH_TARGET)
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        water.performClick()

        composeRule.runOnIdle { assertThat(picked).containsExactly(TrailPlaceSymbol.WATER) }
        kindRow("Water").assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_KIND_PICKER).assertTextEquals("Kind", "Water")
    }

    private fun openKinds() {
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_KIND_PICKER).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun kindRow(label: String): SemanticsNodeInteraction =
        composeRule.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog()))

    // One call each: what the screen keeps as the phone turns belongs to the place in the code that drew it.
    private fun showNewPlace() = show { NewPlace() }

    private fun showEditedPlace() = show { EditedPlace(isEditing = true) }

    private fun show(content: @Composable () -> Unit) {
        composeRule.activityRule.scenario.onActivity { it.setContent(content = content) }
        composeRule.waitForIdle()
    }

    private fun pick(symbol: TrailPlaceSymbol?) {
        picked += symbol
        kind = symbol
    }

    @Composable
    private fun NewPlace() {
        OpenHikesTheme(dynamicColor = false) {
            AddHikePlaceScreen(
                uiState = AddHikePlaceUiState(symbol = kind),
                coordinateProvider = { COORDINATE },
                onNameChange = {},
                onSymbolChange = ::pick,
                onNoteChange = {},
                onAdd = {},
                onCancel = {},
                onDismissSaveRefusal = {}
            )
        }
    }

    @Composable
    private fun EditedPlace(isEditing: Boolean, onStartEdit: () -> Unit = {}) {
        OpenHikesTheme(dynamicColor = false) {
            HikePlaceDetailScreen(
                uiState = HikePlaceDetailUiState(
                    row = TrailPlaceRow(place = PLACE),
                    isLoaded = true,
                    isEditing = isEditing,
                    editSymbol = kind
                ),
                onBack = {},
                onShowOnMap = {},
                onShare = {},
                onStartEdit = onStartEdit,
                onEditNameChange = {},
                onEditSymbolChange = ::pick,
                onEditNoteChange = {},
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

    private companion object {
        val COORDINATE = GeoCoordinate(47.7185, 12.8318)
        val PLACE = TrailPoint(
            id = "own-1",
            hikeId = HikeId("h1"),
            coordinate = COORDINATE,
            name = "Boathouse",
            symbol = TrailPlaceSymbol.VIEWPOINT.rawValue
        )
        val KINDS = listOf(
            "None", "Camp", "Caution", "Junction", "Parking", "Shelter", "Summit", "Viewpoint", "Water"
        )
        val MIN_TOUCH_TARGET = 48.dp
    }
}
