package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-port")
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

    @Test
    fun rtlEditorPlacesBoxesInPhysicalCoordinatesAndRightwardDragMovesRight() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap))

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(modifier = Modifier.size(width = 400.dp, height = 800.dp)) {
                        WalkShareEditorScreen(
                            uiState = state,
                            onAction = { state = applyEditorAction(state, it) },
                            zoneId = ZoneId.of("UTC")
                        )
                    }
                }
            }
        }

        val routeBounds = composeRule
            .onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue))
            .getUnclippedBoundsInRoot()
        val routeCenterX = (routeBounds.left.value + routeBounds.right.value) / 2f
        assertThat(routeCenterX).isWithin(6f).of(280f)

        val statsNode = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
        val before = statsNode.getUnclippedBoundsInRoot()
        val beforeCenterX = (before.left.value + before.right.value) / 2f
        statsNode.performTouchInput {
            swipe(start = center, end = Offset(center.x + 60.dp.toPx(), center.y), durationMillis = 200L)
        }
        composeRule.waitForIdle()

        val after = statsNode.getUnclippedBoundsInRoot()
        val afterCenterX = (after.left.value + after.right.value) / 2f
        assertThat(afterCenterX).isGreaterThan(beforeCenterX + 40f)
        bitmap.recycle()
    }

    @Test
    fun enlargedStatsBoxWithFourMetricsFitsInside320dpPortraitCard() {
        val bitmap = samplePhotoBitmap()
        val enlargedLayout = WalkShareLayout.Standard.copy(
            stats = WalkShareLayout.Standard.stats.copy(scale = 2.2),
            shownStats = listOf(WalkShareStat.DISTANCE, WalkShareStat.TIME, WalkShareStat.SPEED, WalkShareStat.DATE)
        )
        val state = sampleEditorState(bitmap).copy(layout = enlargedLayout)

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.size(width = 320.dp, height = 640.dp)) {
                    WalkShareEditorScreen(
                        uiState = state,
                        onAction = {},
                        zoneId = ZoneId.of("UTC")
                    )
                }
            }
        }

        val bounds = composeRule
            .onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
            .getUnclippedBoundsInRoot()
        assertThat(bounds.left.value).isAtLeast(0f)
        assertThat(bounds.right.value).isAtMost(320f)
        assertThat(bounds.top.value).isAtLeast(0f)
        assertThat(bounds.bottom.value).isAtMost((640.0 * (1.0 - WalkShareLayout.WORDMARK_BAND)).toFloat())
        bitmap.recycle()
    }

    @Test
    fun routeColorControlsRemainUsableWith48dpTargetsAt200PercentFontScaleOn320dp() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap).copy(selectedWidget = WalkShareWidget.ROUTE))

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            OpenHikesTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2f)) {
                    Box(modifier = Modifier.size(width = 320.dp, height = 640.dp)) {
                        WalkShareEditorScreen(
                            uiState = state,
                            onAction = { state = applyEditorAction(state, it) },
                            zoneId = ZoneId.of("UTC")
                        )
                    }
                }
            }
        }

        val whiteOption = composeRule.onNodeWithTag(
            OpenHikesTestTags.walkShareLineColorOption(WalkShareLineColor.WHITE.rawValue)
        )
        val trailOption = composeRule.onNodeWithTag(
            OpenHikesTestTags.walkShareLineColorOption(WalkShareLineColor.TRAIL.rawValue)
        )
        val cardOption = composeRule.onNodeWithTag(
            OpenHikesTestTags.walkShareStyleOption(WalkShareBoxStyle.CARD.rawValue)
        )
        val lineOption = composeRule.onNodeWithTag(
            OpenHikesTestTags.walkShareStyleOption(WalkShareBoxStyle.BARE.rawValue)
        )
        for (node in listOf(cardOption, lineOption, whiteOption, trailOption)) {
            node.assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            assertThat(bounds.width.value).isAtLeast(48f)
            assertThat(bounds.height.value).isAtLeast(48f)
            assertThat(bounds.right.value).isAtMost(320f)
        }
        trailOption.performClick()
        assertThat(state.layout.lineColor).isEqualTo(WalkShareLineColor.TRAIL)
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
        is WalkShareAction.PlaceWidget -> {
            val canvas = state.canvasSize
            if (canvas.width <= 0.0 || canvas.height <= 0.0) {
                state
            } else {
                val fraction = WalkSharePoint(action.center.x / canvas.width, action.center.y / canvas.height)
                val updated = state.layout.withPlacement(
                    action.widget,
                    state.layout.placement(action.widget).copy(center = fraction)
                )
                state.copy(layout = updated)
            }
        }
        is WalkShareAction.SetBoxStyle -> state.copy(layout = state.layout.withStyle(action.widget, action.style))
        is WalkShareAction.SetLineColor -> state.copy(layout = state.layout.copy(lineColor = action.color))
        is WalkShareAction.ToggleStat -> state.copy(layout = state.layout.toggling(action.stat))
        else -> state
    }
}
