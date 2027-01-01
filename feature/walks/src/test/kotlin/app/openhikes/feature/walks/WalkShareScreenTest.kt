package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.WalkShareWidgetPlacement
import app.openhikes.core.testing.android.RecordingHapticFeedback
import app.openhikes.core.ui.testing.LibraryStorageTestTags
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

    private val photos = listOf(
        HikePhoto(id = "p1", hikeId = HikeId("h1"), capturedAtEpochMillis = 1_750_000_000_000L),
        HikePhoto(id = "p2", hikeId = HikeId("h1"), capturedAtEpochMillis = 1_750_000_100_000L)
    )

    @Test
    fun aMissingWalkShowsTheSummaryMessageAfterTheFirstReadAndCanClose() {
        var state by mutableStateOf(WalkShareUiState(HikeId("gone"), "walk"))
        var closed = false
        composeRule.setContent {
            OpenHikesTheme {
                WalkShareScreen(state, { null }, {}, {}, { closed = true })
            }
        }
        val message = composeRule.onNodeWithText("This hike summary is no longer available.")
        message.assertDoesNotExist()
        state = state.copy(isMissingWalk = true)
        message.assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CLOSE).performClick()
        assertThat(closed).isTrue()
    }

    @Test
    fun anUnavailableLibraryShowsTheNoticeAndOnlyOffersClose() {
        val state = WalkShareUiState(HikeId("trail"), "walk", isLibraryUnavailable = true)
        var closed = false
        composeRule.setContent {
            OpenHikesTheme {
                WalkShareScreen(state, { null }, {}, {}, { closed = true })
            }
        }
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithText("This hike summary is no longer available.").assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CLOSE).performClick()
        assertThat(closed).isTrue()
    }

    @Test
    fun theStripBesideTheCardOffersTheMapTheHikesPhotosAndTheLibrary() {
        val actions = mutableListOf<WalkShareAction>()
        var libraryClicked = false
        val bitmap = samplePhotoBitmap()
        val state = sampleEditorState(bitmap).copy(
            offeredPhotos = photos,
            pictureSource = WalkSharePictureSource.Photo("p1"),
            loadingSource = WalkSharePictureSource.Photo("p2"),
            photoLoadFailed = true
        )

        setEditor(state, onAction = { actions += it }, onPickFromLibrary = { libraryClicked = true })

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LOAD_ERROR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkSharePhoto(0)).assertIsSelected()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_MAP).assertIsNotSelected().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkSharePhoto(1)).assertIsNotSelected().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LIBRARY).performClick()

        assertThat(actions).contains(WalkShareAction.ShowMap)
        assertThat(actions).contains(WalkShareAction.SelectHikePhoto(photos[1]))
        assertThat(libraryClicked).isTrue()
        val stripBounds = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_PICTURES).getUnclippedBoundsInRoot()
        val cardBounds = cardBounds()
        assertThat(stripBounds.top).isAtLeast(cardBounds.bottom)
        for (tag in listOf(OpenHikesTestTags.WALK_SHARE_MAP, OpenHikesTestTags.WALK_SHARE_LIBRARY)) {
            val tile = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertThat(tile.width.value).isAtLeast(48f)
            assertThat(tile.height.value).isAtLeast(48f)
        }
        bitmap.recycle()
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun aWideWindowStandsTheStripDownTheSide() {
        val bitmap = samplePhotoBitmap()
        setEditor(sampleEditorState(bitmap).copy(offeredPhotos = photos))

        val stripBounds = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_PICTURES).getUnclippedBoundsInRoot()
        assertThat(stripBounds.left).isAtLeast(cardBounds().right)
        assertThat(stripBounds.height).isGreaterThan(stripBounds.width)
        bitmap.recycle()
    }

    @Test
    fun theCardTakesTheShapeChosenInTheBarAndEachShapeIsNamedForTalkBack() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap))
        setEditor { WalkShareTestScreen(state) { state = applyEditorAction(state, it) } }

        val expected = mapOf(
            WalkShareFormat.STORY to "Story",
            WalkShareFormat.PORTRAIT to "Portrait",
            WalkShareFormat.SQUARE to "Square"
        )
        for ((format, name) in expected) {
            val segment = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareFormat(format.rawValue))
            val description = segment.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
            assertThat(description).containsExactly(name)
            segment.performClick()
            composeRule.waitForIdle()

            segment.assertIsSelected()
            assertThat(state.layout.format).isEqualTo(format)
            val card = cardBounds()
            assertThat((card.width / card.height).toDouble()).isWithin(0.01).of(format.aspect)
        }
        // Story was already selected. Only the two changes tick.
        assertThat(feedback.types).containsExactly(HapticFeedbackType.SegmentTick, HapticFeedbackType.SegmentTick)
        bitmap.recycle()
    }

    @Test
    fun editorExposesTalkBackActionsForBoxesAndAPhotoButNotForTheMap() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap))
        setEditor { WalkShareTestScreen(state) { state = applyEditorAction(state, it) } }

        val statsBox = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
        statsBox.assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue)).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).assertIsEnabled()
        assertThat(customActions(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue)))
            .containsAtLeast("Move Up", "Move Down", "Move Left", "Move Right", "Center", "Larger", "Smaller")
        assertThat(customActions(OpenHikesTestTags.WALK_SHARE_PHOTO_LAYER))
            .containsAtLeast("Zoom In", "Zoom Out", "Move Up", "Move Down")

        state = state.copy(pictureSource = WalkSharePictureSource.Map, mapFormat = WalkShareFormat.STORY)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue)).assertDoesNotExist()
        assertThat(customActions(OpenHikesTestTags.WALK_SHARE_PHOTO_LAYER)).isEmpty()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).assertIsEnabled()

        state = state.copy(layout = state.layout.copy(format = WalkShareFormat.SQUARE))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).assertIsNotEnabled()
        bitmap.recycle()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun accessibilityActionsReportTheDrawnPlacementOfWideStatsAtBothEdges() {
        val bitmap = samplePhotoBitmap()
        val base = sampleEditorState(bitmap)
        var state by mutableStateOf(
            base.copy(
                figures = base.figures!!.copy(
                    title = "Rundwanderung über den Hohen Göll und das Purtschellerhaus zum Kehlsteinhaus"
                ),
                layout = base.layout.copy(format = WalkShareFormat.SQUARE)
            )
        )
        setEditor { WalkShareTestScreen(state) { state = applyEditorAction(state, it) } }

        val widget = WalkShareWidget.STATS
        val stats = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(widget.rawValue))
        fun spokenPlacement() = stats.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

        for (x in listOf(0.0, 1.0)) {
            val anchor = WalkSharePoint(x, 1.0)
            composeRule.runOnIdle {
                state = state.copy(layout = state.layout.withPlacement(widget, WalkShareWidgetPlacement(anchor, 1.0)))
            }
            stats.performCustomAccessibilityActionWithLabel("Larger")
            assertThat(spokenPlacement()).startsWith("Bottom, at ")
            assertThat(state.layout.stats.center).isEqualTo(anchor)
        }

        val enlargedScale = spokenPlacement().substringAfter("at ")
        stats.performCustomAccessibilityActionWithLabel("Center")
        composeRule.waitForIdle()
        assertThat(state.layout.stats.center.x).isWithin(0.001).of(0.5)
        repeat(6) { stats.performCustomAccessibilityActionWithLabel("Move Up") }
        assertThat(spokenPlacement()).isEqualTo("Center, at $enlargedScale")
        stats.performCustomAccessibilityActionWithLabel("Smaller")
        assertThat(spokenPlacement()).startsWith("Center, at ")
        assertThat(spokenPlacement()).isNotEqualTo("Center, at $enlargedScale")
        bitmap.recycle()
    }

    @Test
    fun placementReadsTheFittedScaleOfABoxTooBigForTheCard() {
        val bitmap = samplePhotoBitmap()
        val layout = WalkShareLayout.Standard.copy(format = WalkShareFormat.SQUARE, routeStyle = WalkShareBoxStyle.CARD)
            .withPlacement(WalkShareWidget.ROUTE, WalkShareWidgetPlacement(WalkSharePoint(0.0, 1.0), 2.2))
        setEditor(sampleEditorState(bitmap).copy(layout = layout))

        val route = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue))
        val description = route.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertThat(description).isEqualTo("Center, at 198%")
        bitmap.recycle()
    }

    @Test
    fun placementFollowsTheRenderedCenterAtARegionBoundary() {
        val bitmap = samplePhotoBitmap()
        val base = sampleEditorState(bitmap)
        var state by mutableStateOf(base.copy(layout = base.layout.copy(format = WalkShareFormat.SQUARE)))
        setEditor {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(modifier = Modifier.size(width = 409.dp, height = 700.dp)) {
                    WalkShareTestScreen(state) { }
                }
            }
        }

        val card = cardBounds()
        val boundary = card.width.value / 3.0
        val route = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue))
        for (center in listOf(boundary - 0.1, boundary + 0.1)) {
            composeRule.runOnIdle {
                val placement = WalkShareWidgetPlacement(WalkSharePoint(center / card.width.value, 0.5), 1.0)
                state = state.copy(layout = state.layout.withPlacement(WalkShareWidget.ROUTE, placement))
            }
            val bounds = route.getUnclippedBoundsInRoot()
            val renderedCenter = bounds.left.value - card.left.value + bounds.width.value / 2.0
            val region = if (renderedCenter < boundary) "Left" else "Center"
            assertThat(route.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
                .isEqualTo("$region, at 100%")
        }
        bitmap.recycle()
    }

    @Test
    fun editorTogglesControlsBesideTheBoxEditsStylesAndEnforcesFigureLimit() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap))
        setEditor { WalkShareTestScreen(state) { state = applyEditorAction(state, it) } }

        val statsBox = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
        val routeBox = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue))

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CONTROLS).assertDoesNotExist()
        statsBox.performClick()
        val controls = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CONTROLS).assertIsDisplayed()
        val statsBounds = statsBox.getUnclippedBoundsInRoot()
        assertThat(controls.getUnclippedBoundsInRoot().bottom).isAtMost(statsBounds.top)

        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareStyleOption(WalkShareBoxStyle.CARD.rawValue))
            .performClick()
        assertThat(state.layout.statsStyle).isEqualTo(WalkShareBoxStyle.CARD)

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_FIGURES).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareFigureOption(WalkShareStat.DESCENT.rawValue))
            .assertIsNotEnabled()
            .assertIsOff()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareFigureOption(WalkShareStat.SPEED.rawValue))
            .assertIsEnabled()
            .assertIsOn()
            .performClick()
        assertThat(state.layout.shownStats).doesNotContain(WalkShareStat.SPEED)
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareFigureOption(WalkShareStat.DESCENT.rawValue))
            .assertIsEnabled()
            .performClick()
        assertThat(state.layout.shownStats).contains(WalkShareStat.DESCENT)
        // The date is a switch of its own, apart from the four figures.
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SHOW_DATE).assertIsOn().performClick()
        assertThat(state.layout.showsDate).isFalse()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SHOW_DATE).assertIsOff()

        routeBox.performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareLineColorOption(WalkShareLineColor.BLACK.rawValue))
            .performClick()
        assertThat(state.layout.lineColor).isEqualTo(WalkShareLineColor.BLACK)
        assertThat(feedback.types).containsExactly(HapticFeedbackType.SegmentTick, HapticFeedbackType.SegmentTick)

        routeBox.performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CONTROLS).assertDoesNotExist()
        bitmap.recycle()
    }

    @Test
    fun aBoxDraggedToTheEdgeIsHeldAgainstTheMarginAndRtlDragsMoveInPhysicalCoordinates() {
        val bitmap = samplePhotoBitmap()
        val centered = WalkShareLayout.Standard.withPlacement(
            WalkShareWidget.STATS,
            WalkShareWidgetPlacement(WalkSharePoint(0.5, 0.5), 1.0)
        )
        var state by mutableStateOf(sampleEditorState(bitmap).copy(layout = centered))
        setEditor {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                WalkShareTestScreen(state) { state = applyEditorAction(state, it) }
            }
        }

        val routeBounds = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue))
            .getUnclippedBoundsInRoot()
        val card = cardBounds()
        assertThat(routeBounds.right.value).isWithin(1.5f).of(card.right.value - card.width.value * 0.045f)

        val statsNode = composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
        val before = statsNode.getUnclippedBoundsInRoot()
        val settledPlacement = statsNode.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        statsNode.performTouchInput {
            down(center)
            moveBy(Offset(x = 400.dp.toPx(), y = 0f))
        }
        assertThat(statsNode.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
            .isEqualTo(settledPlacement)
        statsNode.performTouchInput { moveBy(Offset(x = 4.dp.toPx(), y = 0f)) }
        composeRule.waitForIdle()
        assertThat(feedback.types).containsExactly(HapticFeedbackType.GestureThresholdActivate)
        statsNode.performTouchInput { up() }

        val after = statsNode.getUnclippedBoundsInRoot()
        assertThat(feedback.types).hasSize(1)
        assertThat(after.left).isGreaterThan(before.left)
        assertThat(state.layout.stats.center.x).isEqualTo(1.0)
        assertThat(after.right.value).isWithin(1.5f).of(card.right.value - card.width.value * 0.045f)
        bitmap.recycle()
    }

    @Test
    fun enlargedStatsBoxWithFourMetricsStaysInsideTheMarginsOfASquareCard() {
        val bitmap = samplePhotoBitmap()
        val enlarged = WalkShareLayout.Standard
            .copy(
                format = WalkShareFormat.SQUARE,
                shownStats = listOf(
                    WalkShareStat.DISTANCE,
                    WalkShareStat.TIME,
                    WalkShareStat.SPEED,
                    WalkShareStat.DESCENT
                )
            )
            .withPlacement(WalkShareWidget.STATS, WalkShareWidgetPlacement(WalkSharePoint(0.5, 0.5), 2.2))
        val state = sampleEditorState(bitmap).copy(layout = enlarged)
        setEditor(state, rootSize = 320.dp to 640.dp)

        val card = cardBounds()
        val margin = card.width.value * WalkShareLayout.EDGE_MARGIN.toFloat()
        val bounds = composeRule
            .onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
            .getUnclippedBoundsInRoot()
        assertThat(bounds.left.value).isAtLeast(card.left.value + margin - 0.5f)
        assertThat(bounds.right.value).isAtMost(card.right.value - margin + 0.5f)
        assertThat(bounds.top.value).isAtLeast(card.top.value + margin - 0.5f)
        assertThat(bounds.bottom.value)
            .isAtMost(card.top.value + card.height.value * (1f - WalkShareLayout.WORDMARK_BAND.toFloat()) + 0.5f)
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
                        WalkShareTestScreen(state) { state = applyEditorAction(state, it) }
                    }
                }
            }
        }

        val options = WalkShareLineColor.pickerOrder.map {
            OpenHikesTestTags.walkShareLineColorOption(it.rawValue)
        } + WalkShareBoxStyle.entries.map { OpenHikesTestTags.walkShareStyleOption(it.rawValue) } +
            WalkShareFormat.entries.map { OpenHikesTestTags.walkShareFormat(it.rawValue) } +
            listOf(
                OpenHikesTestTags.WALK_SHARE_HIDE,
                OpenHikesTestTags.WALK_SHARE_LAYOUT,
                OpenHikesTestTags.WALK_SHARE_SEND,
                OpenHikesTestTags.WALK_SHARE_CLOSE
            )
        for (tag in options) {
            val node = composeRule.onNodeWithTag(tag).assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            assertThat(bounds.width.value).isAtLeast(48f)
            assertThat(bounds.height.value).isAtLeast(48f)
            assertThat(bounds.left.value).isAtLeast(0f)
            assertThat(bounds.right.value).isAtMost(320f)
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareLineColorOption(WalkShareLineColor.TRAIL.rawValue))
            .performClick()
        assertThat(state.layout.lineColor).isEqualTo(WalkShareLineColor.TRAIL)
        bitmap.recycle()
    }

    @Test
    fun theLayoutMenuTakesBoxesOffTheCardAndPutsThemBackAndResetsTheLayout() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap).copy(elevation = sampleElevation))
        setEditor { WalkShareTestScreen(state) { state = applyEditorAction(state, it) } }
        val route = OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue)
        val elevation = OpenHikesTestTags.walkShareBox(WalkShareWidget.ELEVATION.rawValue)

        composeRule.onNodeWithTag(elevation).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LAYOUT).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareLayoutBox(WalkShareWidget.ROUTE.rawValue))
            .assertIsOn()
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareLayoutBox(WalkShareWidget.ELEVATION.rawValue))
            .assertIsOff()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        assertThat(state.layout.hidden).containsExactly(WalkShareWidget.ROUTE)
        composeRule.onNodeWithTag(route).assertDoesNotExist()
        composeRule.onNodeWithTag(elevation).assertExists()
        assertThat(customActions(elevation)).contains("Hide")

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_RESET).performClick()
        composeRule.waitForIdle()
        assertThat(state.layout).isEqualTo(WalkShareLayout.Standard)
        composeRule.onNodeWithTag(route).assertExists()
        composeRule.onNodeWithTag(elevation).assertDoesNotExist()
        bitmap.recycle()
    }

    @Test
    fun aBoxIsHiddenFromItsOptionsOrByTalkBackAndAProfileIsOfferedOnlyWithHeights() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap).copy(selectedWidget = WalkShareWidget.ROUTE))
        setEditor { WalkShareTestScreen(state) { state = applyEditorAction(state, it) } }

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_HIDE).performClick()
        composeRule.waitForIdle()
        assertThat(state.layout.hidden).contains(WalkShareWidget.ROUTE)
        assertThat(state.selectedWidget).isNull()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_CONTROLS).assertDoesNotExist()

        val stats = OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue)
        val hide = composeRule.onNodeWithTag(stats).fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .first { it.label == "Hide" }
        composeRule.runOnIdle { hide.action() }
        composeRule.onNodeWithTag(stats).assertDoesNotExist()

        // A trail with no heights has no profile to show.
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LAYOUT).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareLayoutBox(WalkShareWidget.ELEVATION.rawValue))
            .assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.walkShareLayoutBox(WalkShareWidget.STATS.rawValue))
            .assertIsOff()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(stats).assertExists()
        bitmap.recycle()
    }

    @Test
    fun theFiguresBoxReadsTheDateWhenItPrintsIt() {
        val bitmap = samplePhotoBitmap()
        var state by mutableStateOf(sampleEditorState(bitmap))
        setEditor { WalkShareTestScreen(state) { state = applyEditorAction(state, it) } }
        val stats = OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue)
        fun spoken() = composeRule.onNodeWithTag(stats).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()

        assertThat(spoken()).startsWith("Hike Figures, Thumsee Loop, Jun 15, 2025, Distance 2.7 km")
        state = state.copy(layout = state.layout.copy(showsDate = false))
        composeRule.waitForIdle()
        assertThat(spoken()).startsWith("Hike Figures, Thumsee Loop, Distance 2.7 km")
        bitmap.recycle()
    }

    /**
     * The box on the editor's card is the box the export draws, scaled: measured once on the
     * reference card, so a long name wraps and shrinks the same way in both.
     */
    @Test
    fun theFiguresBoxIsTheExportsBoxScaledToTheCard() {
        val bitmap = samplePhotoBitmap()
        val longTitle = "Rundwanderung über den Hohen Göll und das Purtschellerhaus zum Kehlsteinhaus"
        val base = sampleEditorState(bitmap)
        val state = base.copy(figures = base.figures!!.copy(title = longTitle))
        setEditor(state, rootSize = 320.dp to 640.dp)

        val card = cardBounds()
        val bounds = composeRule
            .onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
            .getUnclippedBoundsInRoot()
        val content = WalkShareFormatting.statsContent(
            figures = state.figures!!,
            layout = state.layout,
            unit = state.distanceUnit,
            untitledHike = context.getString(R.string.walk_share_fallback_hike_title),
            captionFor = { stat -> context.getString(WalkShareFormatting.captionRes(stat)) },
            fullNameFor = { stat -> context.getString(WalkShareFormatting.fullNameRes(stat)) },
            locale = java.util.Locale.US,
            zoneId = ZoneId.of("UTC")
        )
        val exported = WalkShareStatsLayout.fitted(
            content = content,
            style = state.layout.statsStyle,
            scale = 1f,
            canvas = WalkShareCardGeometry.referenceCanvas(state.layout.format)
        )
        val unit = card.width.value / WalkShareLayout.REFERENCE_WIDTH.toFloat()

        assertThat(bounds.height.value).isWithin(1.5f).of(exported.size.height.toFloat() * unit)
        assertThat(bounds.right.value).isAtMost(card.right.value - card.width.value * 0.045f + 0.5f)
        bitmap.recycle()
    }

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val sampleElevation = WalkShareElevationShape(
        profile = listOf(listOf(WalkSharePoint(0.0, 1.0), WalkSharePoint(0.5, 0.0), WalkSharePoint(1.0, 0.6))),
        walked = listOf(0.0..0.5)
    )

    private fun setEditor(
        state: WalkShareUiState,
        onAction: (WalkShareAction) -> Unit = {},
        onPickFromLibrary: () -> Unit = {},
        rootSize: Pair<Dp, Dp>? = null
    ) {
        setEditor {
            if (rootSize != null) {
                Box(modifier = Modifier.size(width = rootSize.first, height = rootSize.second)) {
                    WalkShareTestScreen(state, onPickFromLibrary, onAction)
                }
            } else {
                WalkShareTestScreen(state, onPickFromLibrary, onAction)
            }
        }
    }

    private val feedback = RecordingHapticFeedback()

    private fun setEditor(content: @Composable () -> Unit) {
        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                OpenHikesTheme(dynamicColor = false) { content() }
            }
        }
    }

    @Composable
    private fun WalkShareTestScreen(
        state: WalkShareUiState,
        onPickFromLibrary: () -> Unit = {},
        onAction: (WalkShareAction) -> Unit
    ) {
        WalkShareScreen(
            uiState = state,
            loadThumbnailBytes = { null },
            onPickFromLibrary = onPickFromLibrary,
            onAction = onAction,
            onClose = {},
            zoneId = ZoneId.of("UTC")
        )
    }

    /** The card fills the picture layer, which is the card's own size. */
    private fun cardBounds(): DpRect =
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_PHOTO_LAYER).getUnclippedBoundsInRoot()

    private fun customActions(tag: String): List<String> = composeRule.onNodeWithTag(tag)
        .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
        ?.map { it.label }.orEmpty()

    private fun samplePhotoBitmap(): Bitmap = createBitmap(400, 300, Bitmap.Config.ARGB_8888).also {
        Canvas(it).drawColor(Color.rgb(34, 92, 64))
    }

    private fun sampleEditorState(bitmap: Bitmap): WalkShareUiState = WalkShareUiState(
        hikeId = HikeId("h1"),
        walkId = "w1",
        hikeTitle = "Thumsee Loop",
        isRouteReady = true,
        picture = bitmap.asImageBitmap(),
        pictureSize = WalkShareSize(400.0, 300.0),
        pictureSource = WalkSharePictureSource.Library,
        figures = WalkShareFigures(
            title = "Thumsee Loop",
            coveredMeters = 2_710.0,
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

    private fun applyEditorAction(state: WalkShareUiState, action: WalkShareAction): WalkShareUiState {
        val session = WalkShareSessionData(selectedWidget = state.selectedWidget, canvasSize = state.canvasSize)
        val mutation = WalkShareEditorReducer.reduce(session, state.layout, action)
        return state.copy(
            layout = mutation.persistedLayout ?: state.layout,
            selectedWidget = mutation.session.selectedWidget,
            canvasSize = mutation.session.canvasSize
        )
    }
}
