package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HikeRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val loop = HikeSummary(
        id = HikeId("loop"),
        title = "Thumsee Loop",
        distanceMeters = 5_200.0,
        dateEpochMillis = 1_767_225_600_000L
    )
    private val ridge = HikeSummary(
        id = HikeId("ridge"),
        title = "Evening Alpine Crest",
        distanceMeters = 9_150.0,
        dateEpochMillis = 1_767_182_400_000L
    )
    private val hasLongClickAction = SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)
    private val loopSketch = requireNotNull(
        HikeLineSketch.fit(
            listOf(
                listOf(
                    GeoCoordinate(47.0, 12.0),
                    GeoCoordinate(47.0, 12.01),
                    GeoCoordinate(47.01, 12.01),
                    GeoCoordinate(47.0, 12.0)
                )
            )
        )
    )

    @Test
    fun aLandingLineRedrawsItsOwnTileWithoutRecomposingTheListOrChangingWhatTheRowSays() {
        val lineState = mutableStateOf(emptyMap<HikeId, HikeLineSketch>())
        val lines = HikeLineLookup<HikeId> { lineState.value[it] }
        var listCompositions = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SideEffect { listCompositions += 1 }
                Column {
                    for (hike in listOf(loop, ridge)) {
                        HikeRow(
                            hike = hike,
                            distanceUnit = DistanceUnit.METRIC,
                            isSelected = false,
                            onClick = {},
                            onDeleteClick = {},
                            lines = lines
                        )
                    }
                }
            }
        }
        lineAt(loop).assertDoesNotExist()
        val spokenBefore = spokenRow(loop)

        lineState.value = mapOf(loop.id to loopSketch)
        composeRule.waitForIdle()

        lineAt(loop).assertExists()
        lineAt(ridge).assertDoesNotExist()
        assertThat(listCompositions).isEqualTo(1)
        assertThat(spokenRow(loop)).isEqualTo(spokenBefore)
        assertThat(spokenBefore).hasSize(2)
        assertThat(spokenBefore.first()).isEqualTo("Thumsee Loop")
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(loop.id.value)).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun aRowWithNoLookupLeadsWithItsStandInIcon() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeRow(
                    hike = loop,
                    distanceUnit = DistanceUnit.METRIC,
                    isSelected = false,
                    isRecording = true,
                    onClick = {},
                    onDeleteClick = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(loop.id.value)).assertExists()
        lineAt(loop).assertDoesNotExist()
    }

    @Test
    fun aLongPressPlaysTheLongPressHapticAndOffersReorderAndDeleteInAMenuOnTheRow() {
        val haptics = mutableListOf<HapticFeedbackType>()
        var opened = 0
        var deleted = 0
        var reorderRequested = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalHapticFeedback provides RecordingHaptics(haptics)) {
                    HikeRow(
                        hike = loop,
                        distanceUnit = DistanceUnit.METRIC,
                        isSelected = false,
                        onClick = { opened += 1 },
                        onDeleteClick = { deleted += 1 },
                        onRequestReorder = { reorderRequested += 1 }
                    )
                }
            }
        }
        // Nothing but the row's own tap target sits on it.
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowDelete(loop.id.value)).assertDoesNotExist()

        row(loop).performTouchInput { longClick() }

        assertThat(haptics).containsExactly(HapticFeedbackType.LongPress)
        composeRule.onNodeWithText("Reorder Hikes").assertIsDisplayed()
        composeRule.onNodeWithText("Delete Hike").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowDelete(loop.id.value)).performClick()

        assertThat(deleted).isEqualTo(1)
        assertThat(opened).isEqualTo(0)
        assertThat(reorderRequested).isEqualTo(0)
        composeRule.onNodeWithText("Delete Hike").assertDoesNotExist()

        row(loop).performTouchInput { longClick() }
        composeRule.onNodeWithText("Reorder Hikes").performClick()
        assertThat(reorderRequested).isEqualTo(1)
        assertThat(deleted).isEqualTo(1)
        composeRule.onNodeWithText("Delete Hike").assertDoesNotExist()
    }

    @Test
    fun deleteIsAnActionOnTheRowItselfSoTalkBackAndSwitchAccessNeedNoLongPress() {
        var deleted = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeRow(
                    hike = loop,
                    distanceUnit = DistanceUnit.METRIC,
                    isSelected = false,
                    onClick = {},
                    onDeleteClick = { deleted += 1 }
                )
            }
        }

        assertThat(actionLabels(loop)).containsExactly("Delete Thumsee Loop")
        composeRule.runOnIdle { performAction(loop, "Delete Thumsee Loop") }

        assertThat(deleted).isEqualTo(1)
        // It asks through the caller's confirmation, straight from the row: no menu opens on the way.
        composeRule.onNodeWithText("Delete Hike").assertDoesNotExist()
    }

    @Test
    fun aRowBeingReorderedOffersOnlyItsMovesAndNoLongPressOrDelete() {
        var isReordering by mutableStateOf(false)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeRow(
                    hike = loop,
                    distanceUnit = DistanceUnit.METRIC,
                    isSelected = false,
                    onClick = {},
                    onDeleteClick = {},
                    isReordering = isReordering,
                    canMoveDown = isReordering,
                    onRequestReorder = {}
                )
            }
        }
        row(loop).assert(hasLongClickAction)

        isReordering = true
        composeRule.waitForIdle()

        row(loop).assertHasNoClickAction().assert(!hasLongClickAction)
        assertThat(actionLabels(loop)).containsExactly("Move Thumsee Loop down")
    }

    @Test
    fun theMenuTakesNoDeleteOnceReorderModeStartsWhileItIsStillLeaving() {
        var isReordering by mutableStateOf(false)
        var deleted = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeRow(
                    hike = loop,
                    distanceUnit = DistanceUnit.METRIC,
                    isSelected = false,
                    onClick = {},
                    onDeleteClick = { deleted += 1 },
                    isReordering = isReordering,
                    onRequestReorder = { isReordering = true }
                )
            }
        }
        row(loop).performTouchInput { longClick() }
        composeRule.onNodeWithText("Reorder Hikes").assertIsDisplayed()

        // Hold the clock so the menu's exit animation cannot finish on its own.
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("Reorder Hikes").performClick()
        composeRule.mainClock.advanceTimeByFrame()

        // The move controls are live, so the menu is gone at once rather than fading with Delete in it.
        composeRule.onNodeWithText("Delete Hike").assertDoesNotExist()
        assertThat(deleted).isEqualTo(0)
    }

    @Test
    fun aMenuOnItsWayOutTakesNoSecondChoice() {
        var deleted = 0
        var reorderRequested = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeRow(
                    hike = loop,
                    distanceUnit = DistanceUnit.METRIC,
                    isSelected = false,
                    onClick = {},
                    onDeleteClick = { deleted += 1 },
                    // As in the library, where reorder mode arrives through the view model's state a
                    // moment after the choice.
                    onRequestReorder = { reorderRequested += 1 }
                )
            }
        }
        row(loop).performTouchInput { longClick() }
        composeRule.onNodeWithText("Reorder Hikes").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("Reorder Hikes").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithText("Delete Hike").performClick()

        assertThat(reorderRequested).isEqualTo(1)
        assertThat(deleted).isEqualTo(0)
    }

    @Test
    fun aRowOfferingNothingButItsTapHasNoLongPressAndNoActions() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Column {
                    // As in search results: a tap, nothing more.
                    HikeRow(hike = loop, distanceUnit = DistanceUnit.METRIC, isSelected = false, onClick = {})
                    // The walk under way, pinned at the top: it cannot be moved, and here cannot be deleted.
                    HikeRow(
                        hike = ridge,
                        distanceUnit = DistanceUnit.METRIC,
                        isSelected = false,
                        onClick = {},
                        isPinned = true,
                        onRequestReorder = {}
                    )
                }
            }
        }

        for (hike in listOf(loop, ridge)) {
            row(hike).assertHasClickAction().assert(!hasLongClickAction)
            assertThat(actionLabels(hike)).isEmpty()
        }
    }

    private fun row(hike: HikeSummary) = composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(hike.id.value))

    private fun actionLabels(hike: HikeSummary): List<String> = row(hike)
        .fetchSemanticsNode()
        .config
        .getOrNull(SemanticsActions.CustomActions)
        .orEmpty()
        .map { it.label }

    private fun performAction(hike: HikeSummary, label: String) {
        val action = row(hike).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
            .single { it.label == label }
        assertThat(action.action()).isTrue()
    }

    private fun lineAt(hike: HikeSummary) =
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowLine(hike.id.value), useUnmergedTree = true)

    private fun spokenRow(hike: HikeSummary): List<String> = composeRule
        .onNodeWithTag(OpenHikesTestTags.hikeRow(hike.id.value))
        .fetchSemanticsNode()
        .config
        .getOrNull(SemanticsProperties.Text)
        .orEmpty()
        .map { it.text }

    /** Keeps what the row asked the device to play, in order. */
    private class RecordingHaptics(private val played: MutableList<HapticFeedbackType>) : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            played += hapticFeedbackType
        }
    }
}
