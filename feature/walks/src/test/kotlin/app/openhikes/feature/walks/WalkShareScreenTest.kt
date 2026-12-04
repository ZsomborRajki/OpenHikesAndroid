package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.graphics.createBitmap
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WalkShareScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pickerShowsLibraryButtonOfferedPhotosAndLoadErrorDialog() {
        var libraryClicked = false
        var pickedPhotoId: String? = null
        val photos = listOf(
            HikePhoto(id = "p1", hikeId = HikeId("h1"), capturedAtEpochMillis = 1_750_000_000_000L),
            HikePhoto(id = "p2", hikeId = HikeId("h1"), capturedAtEpochMillis = 1_750_000_100_000L)
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WalkSharePickerScreen(
                    uiState = WalkShareUiState(
                        hikeId = HikeId("h1"),
                        walkId = "w1",
                        isRouteReady = true,
                        offeredPhotos = photos,
                        photoLoadFailed = true
                    ),
                    loadThumbnailBytes = { null },
                    onPickFromLibrary = { libraryClicked = true },
                    onSelectPhoto = { pickedPhotoId = it.id },
                    onDismissLoadError = {},
                    onClose = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LOAD_ERROR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LIBRARY).assertIsEnabled().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkSharePhoto(0)).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkSharePhoto(1)).assertIsDisplayed()
        assertThat(libraryClicked).isTrue()
        assertThat(pickedPhotoId).isEqualTo("p1")
    }

    @Test
    fun editorExposesTalkBackActionsForBoxesAndPhotoLayer() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap))

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WalkShareEditorScreen(
                    uiState = state,
                    onAction = { state = applyEditorAction(state, it) },
                    zoneId = ZoneId.of("UTC")
                )
            }
        }

        val statsBox = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
        statsBox.assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue)).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).assertIsEnabled()

        val statsActions = statsBox.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
            ?.map { it.label }.orEmpty()
        assertThat(statsActions)
            .containsAtLeast("Move Up", "Move Down", "Move Left", "Move Right", "Center", "Larger", "Smaller")
        val photoActions = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_PHOTO_LAYER)
            .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
            ?.map { it.label }.orEmpty()
        assertThat(photoActions).containsAtLeast("Zoom In", "Zoom Out", "Move Up", "Move Down")
        bitmap.recycle()
    }

    @Test
    fun editorTogglesControlsEditsStylesAndEnforcesFigureLimit() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap))

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WalkShareEditorScreen(
                    uiState = state,
                    onAction = { state = applyEditorAction(state, it) },
                    zoneId = ZoneId.of("UTC")
                )
            }
        }

        val statsBox = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
        val routeBox = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue))

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CONTROLS).assertDoesNotExist()
        statsBox.performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CONTROLS).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareStyleOption(WalkShareBoxStyle.BARE.rawValue))
            .performClick()
        assertThat(state.layout.statsStyle).isEqualTo(WalkShareBoxStyle.BARE)

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_FIGURES).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareFigureOption(WalkShareStat.DATE.rawValue))
            .assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareFigureOption(WalkShareStat.SPEED.rawValue))
            .assertIsEnabled()
            .performClick()
        assertThat(state.layout.shownStats).doesNotContain(WalkShareStat.SPEED)
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareFigureOption(WalkShareStat.DATE.rawValue))
            .assertIsEnabled()
            .performClick()
        assertThat(state.layout.shownStats).contains(WalkShareStat.DATE)

        routeBox.performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareLineColorOption(WalkShareLineColor.TRAIL.rawValue))
            .performClick()
        assertThat(state.layout.lineColor).isEqualTo(WalkShareLineColor.TRAIL)

        routeBox.performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CONTROLS).assertDoesNotExist()
        bitmap.recycle()
    }

    private fun samplePhotoBitmap(): Bitmap = createBitmap(400, 300, Bitmap.Config.ARGB_8888).also {
        Canvas(it).drawColor(Color.rgb(34, 92, 64))
    }

    private fun sampleEditorState(bitmap: Bitmap): WalkShareUiState = WalkShareUiState(
        hikeId = HikeId("h1"),
        walkId = "w1",
        hikeTitle = "Thumsee Loop",
        isRouteReady = true,
        stage = WalkShareStage.EDITOR,
        editorPhoto = bitmap.asImageBitmap(),
        editorPhotoSize = WalkShareSize(400.0, 300.0),
        figures = WalkShareFigures(
            title = "Thumsee Loop",
            walkedMeters = 2_710.0,
            activeSeconds = 2_700.0,
            ascentMeters = 142.0,
            descentMeters = 120.0,
            completion = 0.5,
            startedAtEpochMillis = 1_750_000_000_000L
        ),
        shape = WalkShareRouteShape(
            trail = listOf(listOf(WalkSharePoint(0.0, 1.0), WalkSharePoint(1.0, 0.0))),
            walked = listOf(listOf(WalkSharePoint(0.0, 1.0), WalkSharePoint(0.5, 0.5)))
        ),
        layout = WalkShareLayout.Standard
    )

    private fun applyEditorAction(state: WalkShareUiState, action: WalkShareAction): WalkShareUiState = when (action) {
        is WalkShareAction.SetCanvasSize -> state.copy(canvasSize = action.size)
        is WalkShareAction.SelectWidget -> state.copy(selectedWidget = action.widget)
        is WalkShareAction.SetBoxStyle -> state.copy(layout = state.layout.withStyle(action.widget, action.style))
        is WalkShareAction.SetLineColor -> state.copy(layout = state.layout.copy(lineColor = action.color))
        is WalkShareAction.ToggleStat -> state.copy(layout = state.layout.toggling(action.stat))
        else -> state
    }
}
