package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MapActivityCapsuleLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun narrowSidePanelWindowKeepsReturnToRecordingAndControlsAccessible() {
        val openedActivities = mutableListOf<MapActivity>()
        setNarrowSidePanelRecordingContent(fontScale = 1.0f) { openedActivities.add(it) }

        val statusNode = composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS)
        val stopNode = composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP)
        val pauseNode = composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)

        statusNode.assertIsDisplayed()
        stopNode.assertIsDisplayed()
        pauseNode.assertIsDisplayed()

        val statusBounds = statusNode.getUnclippedBoundsInRoot()
        val stopBounds = stopNode.getUnclippedBoundsInRoot()
        val pauseBounds = pauseNode.getUnclippedBoundsInRoot()

        assertThat(statusBounds.width.value).isAtLeast(48f)
        assertThat(statusBounds.height.value).isAtLeast(48f)
        assertThat(stopBounds.width.value).isAtLeast(48f)
        assertThat(stopBounds.height.value).isAtLeast(48f)
        assertThat(pauseBounds.width.value).isAtLeast(48f)
        assertThat(pauseBounds.height.value).isAtLeast(48f)
        assertThat(statusBounds.right.value).isAtMost(320f)
        assertThat(statusBounds.bottom.value).isAtMost(400f)
        assertThat(stopBounds.right.value).isAtMost(320f)
        assertThat(stopBounds.bottom.value).isAtMost(400f)
        assertThat(pauseBounds.right.value).isAtMost(320f)
        assertThat(pauseBounds.bottom.value).isAtMost(400f)
        assertThat(stopBounds.top.value).isAtLeast(statusBounds.bottom.value)
        assertThat(pauseBounds.top.value).isAtLeast(stopBounds.bottom.value)

        statusNode.performClick()
        assertThat(openedActivities).containsExactly(MapActivity.Recording)
    }

    @Test
    fun narrowSidePanelWindowAtDoubleFontScaleKeepsReturnToRecordingReachable() {
        val openedActivities = mutableListOf<MapActivity>()
        setNarrowSidePanelRecordingContent(fontScale = 2.0f) { openedActivities.add(it) }

        val statusNode = composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS)
        statusNode.assertIsDisplayed()
        assertThat(statusNode.getUnclippedBoundsInRoot().width.value).isAtLeast(48f)
        assertThat(statusNode.getUnclippedBoundsInRoot().height.value).isAtLeast(48f)

        statusNode.performClick()
        assertThat(openedActivities).containsExactly(MapActivity.Recording)
    }

    private fun setNarrowSidePanelRecordingContent(fontScale: Float, onOpenActivity: (MapActivity) -> Unit) {
        val recordingSession = MutableStateFlow(
            RecordingSessionState(
                phase = RecordingPhase.RECORDING,
                sessionId = "rec-narrow",
                sessionStartedAtEpochMillis = 1_781_510_400_000L
            )
        )
        val recordingStats = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 1_450.0, pointCount = 12))

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.size(width = 320.dp, height = 400.dp)) {
                        MapFloatingControls(
                            shellLayout = ShellLayout.SIDE_PANEL,
                            sheetDetent = SheetDetent.PEEK,
                            sheetTopOffsetProvider = { 0f },
                            sidePanelEdge = 136.32.dp,
                            overlayState = MapOverlayState(),
                            showAttributionDialog = false,
                            onOpenMapModes = {},
                            onZoomIn = {},
                            onZoomOut = {},
                            onResetNorth = {},
                            onOpenAttributionDialog = {},
                            onDismissAttributionDialog = {},
                            onOpenUrl = {},
                            isRecordingActive = true,
                            activityChrome = MapActivityChromeState(
                                recordingSessionFlow = recordingSession,
                                recordingStatsFlow = recordingStats,
                                recordingElapsedSecondsProvider = { 75.0 },
                                recordingOnTop = false,
                                onOpenActivity = onOpenActivity
                            )
                        )
                    }
                }
            }
        }
    }
}
