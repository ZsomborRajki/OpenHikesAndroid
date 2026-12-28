package app.openhikes.feature.photos

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoLibraryAsset
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "fr-w800dp-h360dp-land-mdpi", fontScale = 2f)
class PhotoDiscoveryResultsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val matches = List(12) {
        LibraryPhotoMatch(
            asset = PhotoLibraryAsset("photo-$it", 1_750_000_030_000L),
            coordinate = GeoCoordinate(47.7, 12.8),
            evidence = PhotoMatchEvidence.TIME,
            secondsFromFix = 0.0
        )
    }
    private lateinit var insetsView: View
    private val actions = mutableListOf<PhotoDiscoveryAction>()

    @Test
    fun fullSelectionLeavesRoomToReviewAndChangeTheLastPhoto() {
        show(selected = true)
        val grid = node(OpenHikesTestTags.PHOTO_DISCOVERY_GRID)
        assertThat(grid.getBoundsInRoot().height.value).isAtLeast(104f)
        node(OpenHikesTestTags.PHOTO_DISCOVERY_ADD_BUTTON).assertIsEnabled()
        val count = node(OpenHikesTestTags.PHOTO_DISCOVERY_SELECTION_COUNT)
        count.assertTextEquals("12 sur 12 sélectionnées")
        assertThat(count.getBoundsInRoot().width.value).isAtLeast(200f)
        assertLastPhotoReachable()
    }

    @Test
    fun emptySelectionCanStillSelectAllAndInspectPhotos() {
        show(selected = false)
        node(OpenHikesTestTags.PHOTO_DISCOVERY_ADD_BUTTON).assertIsNotEnabled()
        node(OpenHikesTestTags.PHOTO_DISCOVERY_SELECTION_COUNT).assertTextEquals("0 sur 12 sélectionnées")
        assertToggleReachable()
        assertLastPhotoReachable()
    }

    @Test
    @Config(qualifiers = "hu-w800dp-h360dp-land-mdpi", fontScale = 2f)
    fun longLabelsAndBothErrorsScrollAboveTheNavigationBar() {
        show(selected = true, failed = true)
        composeRule.runOnIdle {
            val bars = WindowInsets.Type.navigationBars()
            insetsView.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(bars, Insets.of(0, 0, 0, 80))
                    .setVisible(bars, true)
                    .build()
            )
        }
        val grid = node(OpenHikesTestTags.PHOTO_DISCOVERY_GRID)
        assertThat(grid.getBoundsInRoot().bottom.value).isAtMost(240f)
        assertThat(grid.getBoundsInRoot().height.value).isAtLeast(104f)
        for (tag in listOf(
            OpenHikesTestTags.PHOTO_DISCOVERY_IMPORT_FAILED,
            OpenHikesTestTags.PHOTO_DISCOVERY_SELECT_ALL_BUTTON,
            OpenHikesTestTags.PHOTO_DISCOVERY_SELECTION_COUNT,
            OpenHikesTestTags.PHOTO_DISCOVERY_PICK_FAILED,
            OpenHikesTestTags.PHOTO_DISCOVERY_PICK_BUTTON
        )) {
            grid.performScrollToNode(hasTestTag(tag))
            node(tag).performScrollTo().assertIsDisplayed()
            if (tag == OpenHikesTestTags.PHOTO_DISCOVERY_SELECT_ALL_BUTTON) {
                node(tag).assertTextEquals("Kijelölés megszüntetése")
                assertToggleReachable()
            }
        }
        assertLastPhotoReachable()
    }

    @Test
    fun aTallImportErrorScrollsInTheDockedBarWithoutCoveringTheGrid() {
        show(selected = true, failed = true, height = { 356.dp })
        val grid = node(OpenHikesTestTags.PHOTO_DISCOVERY_GRID)
        assertThat(grid.getBoundsInRoot().height.value).isAtLeast(104f)
        node(OpenHikesTestTags.PHOTO_DISCOVERY_IMPORT_FAILED).assertIsDisplayed()
        node(OpenHikesTestTags.PHOTO_DISCOVERY_SELECTION_COUNT).performScrollTo().assertIsDisplayed()
        node(OpenHikesTestTags.PHOTO_DISCOVERY_SELECT_ALL_BUTTON).performScrollTo()
        assertToggleReachable()
        assertLastPhotoReachable()
    }

    @Test
    fun wholeTitleStaysOpenWhenTheHeaderMovesIntoTheScrolledGrid() {
        val height = mutableStateOf(320.dp)
        show(selected = true, height = { height.value })
        node(OpenHikesTestTags.PHOTO_DISCOVERY_GRID).performScrollToKey(matches.last().id)
        val title = "Photos de cette randonnée"
        composeRule.onNodeWithText(title).performClick()
        val dialogTitle = composeRule.onNode(hasText(title) and hasAnyAncestor(isDialog()))
        dialogTitle.assertIsDisplayed()

        composeRule.runOnIdle { height.value = 240.dp }
        dialogTitle.assertIsDisplayed()
        composeRule.runOnIdle { height.value = 320.dp }
        dialogTitle.assertIsDisplayed()
        composeRule.onNodeWithText("Fermer").performClick()
        dialogTitle.assertDoesNotExist()
    }

    private fun assertToggleReachable() {
        val toggle = node(OpenHikesTestTags.PHOTO_DISCOVERY_SELECT_ALL_BUTTON)
        val bounds = toggle.assertIsDisplayed().getBoundsInRoot()
        assertThat(bounds.height.value).isAtLeast(48f)
        assertThat(bounds.width.value).isAtLeast(48f)
        toggle.performTouchInput { click() }
        assertThat(actions.last()).isEqualTo(PhotoDiscoveryAction.ToggleSelectAll)
    }

    private fun assertLastPhotoReachable() {
        val tag = OpenHikesTestTags.discoveredPhoto(matches.lastIndex)
        node(OpenHikesTestTags.PHOTO_DISCOVERY_GRID).performScrollToKey(matches.last().id)
        val photo = node(tag).performScrollTo().assertIsDisplayed()
        assertThat(photo.getBoundsInRoot().height.value).isAtLeast(48f)
        photo.performTouchInput { click() }
        assertThat(actions.last()).isEqualTo(PhotoDiscoveryAction.ToggleSelection(matches.last().id))
    }

    private fun node(tag: String) = composeRule.onNodeWithTag(tag)

    private fun show(selected: Boolean, failed: Boolean = false, height: () -> Dp = { 320.dp }) {
        val results = PhotoDiscoveryPhase.Results(
            matches = matches,
            selectedIds = if (selected) matches.map { it.id }.toSet() else emptySet(),
            importFailed = failed,
            photoReadFailed = failed
        )
        composeRule.setContent {
            val view = LocalView.current
            SideEffect { insetsView = view }
            OpenHikesTheme(dynamicColor = false) {
                PhotoDiscoveryScreen(
                    uiState = PhotoDiscoveryUiState(results),
                    loadThumbnailBytes = { null },
                    onAction = { actions += it },
                    onDone = {},
                    onChoosePhotos = {},
                    modifier = Modifier.size(326.dp, height())
                )
            }
        }
    }
}
