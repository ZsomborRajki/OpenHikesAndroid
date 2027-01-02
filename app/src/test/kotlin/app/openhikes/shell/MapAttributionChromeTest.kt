package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.espresso.Espresso
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.MapScaleReading
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Map credits at 200% text in the windows that leave them least room: an 800×400dp landscape
 * phone, a narrow split, and a portrait phone. Every credit the map needs has to be reachable,
 * readable in full and tappable, in the order and without the repeats the map's style gives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w800dp-h400dp-land", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapAttributionChromeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun terrainWithHikingRoutesInAShortLandscapeWindowReachesWaymarkedTrails() {
        assertEveryCreditIsReachable(MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true))
    }

    @Test
    fun openFreeMapReachesEachCreditInLandscape() {
        assertEveryCreditIsReachable(MapAttribution.forOpenFreeMap(showsHikingRoutes = true))
    }

    @Test
    @Config(sdk = [36], qualifiers = "w360dp-h400dp-port", fontScale = 2.0f)
    fun openFreeMapInANarrowSplitReachesEachCredit() {
        assertEveryCreditIsReachable(MapAttribution.forOpenFreeMap(showsHikingRoutes = true))
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp-port", fontScale = 2.0f)
    fun defaultMapInPortraitReachesEachCredit() {
        assertEveryCreditIsReachable(MapAttribution.forOpenHikes(showsHikingRoutes = true))
    }

    @Test
    @Config(sdk = [36], qualifiers = "ldrtl-w800dp-h400dp-land", fontScale = 2.0f)
    fun rightToLeftLandscapeReachesEachCredit() {
        assertEveryCreditIsReachable(MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true))
    }

    @Test
    fun closeStaysOnScreenAndDismissesAfterScrollingToTheLastCredit() {
        var dismissals = 0
        showDialog(MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true), onDismiss = { dismissals++ })

        composeRule.onAllNodesWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CREDIT).onLast().performScrollTo()
        assertTouchTarget(composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CLOSE).assertIsDisplayed())
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CLOSE).performClick()

        assertThat(dismissals).isEqualTo(1)
    }

    @Test
    fun systemBackDismissesTheCreditsAfterScrolling() {
        var dismissals = 0
        showDialog(MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true), onDismiss = { dismissals++ })

        composeRule.onAllNodesWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CREDIT).onLast().performScrollTo()
        Espresso.pressBack()
        composeRule.waitForIdle()

        assertThat(dismissals).isEqualTo(1)
    }

    @Test
    fun compactCreditKeepsItsTouchTargetBesideTheSidePanelWithAnActivityAndScaleBar() {
        assertCompactCreditFitsBesideTheSidePanel(LayoutDirection.Ltr)
    }

    @Test
    fun compactCreditKeepsItsTouchTargetOnTheStartSideInRightToLeft() {
        assertCompactCreditFitsBesideTheSidePanel(LayoutDirection.Rtl)
    }

    private fun assertEveryCreditIsReachable(attribution: MapAttribution) {
        val openedUrls = mutableListOf<String>()
        showDialog(attribution, onOpenUrl = { openedUrls.add(it) })

        val rows = composeRule.onAllNodesWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CREDIT)
        val shownTexts = rows.fetchSemanticsNodes().map { node ->
            node.config[SemanticsProperties.Text].map { it.text }
        }
        // The style's own order, each credit once, each with its full text and its whole link.
        assertThat(shownTexts).containsExactlyElementsIn(
            attribution.credits.map { listOf(it.plainText, it.url) }
        ).inOrder()

        attribution.credits.forEachIndexed { index, credit ->
            val row = rows[index].performScrollTo().assertIsDisplayed()
            assertTouchTarget(row)
            row.performClick()
            assertThat(openedUrls.last()).isEqualTo(credit.url)
        }
        assertThat(openedUrls).containsExactlyElementsIn(attribution.credits.map { it.url }).inOrder()

        // Scrolled all the way down, the title and Close are still there.
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CLOSE).assertIsDisplayed()
    }

    private fun assertTouchTarget(node: SemanticsNodeInteraction) {
        val bounds = node.getUnclippedBoundsInRoot()
        assertThat(bounds.height.value).isAtLeast(TOUCH_TARGET_DP)
    }

    private fun showDialog(attribution: MapAttribution, onDismiss: () -> Unit = {}, onOpenUrl: (String) -> Unit = {}) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapAttributionDialog(attribution = attribution, onDismiss = onDismiss, onOpenUrl = onOpenUrl)
            }
        }
    }

    private fun assertCompactCreditFitsBesideTheSidePanel(layoutDirection: LayoutDirection) {
        val scale = MutableStateFlow(MapScaleBarPolicy.reading(latitude = 47.7215, zoom = 12.0))
        var opened = 0
        showSidePanelChrome(layoutDirection, scale, onOpenAttributionDialog = { opened++ })
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        // Zooming brings the scale bar up over the credit.
        scale.value = MapScaleBarPolicy.reading(latitude = 47.7215, zoom = 13.0)
        composeRule.mainClock.advanceTimeBy(SETTLE_MILLIS)

        val pill = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).assertIsDisplayed()
        val pillBounds = pill.getUnclippedBoundsInRoot()
        val capsuleParts = listOf(
            OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS,
            OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE,
            OpenHikesTestTags.ACTIVITY_CAPSULE_STOP
        ).map { composeRule.onNodeWithTag(it).assertIsDisplayed().getUnclippedBoundsInRoot() }
        val capsuleTop = capsuleParts.minOf { it.top }
        val capsuleBottom = capsuleParts.maxOf { it.bottom }
        val bar = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR).assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val myLocation = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)
            .getUnclippedBoundsInRoot()

        assertTouchTarget(pill)
        assertThat(pillBounds.bottom.value).isAtMost(WINDOW_HEIGHT_DP)
        assertThat(pillBounds.top).isAtLeast(capsuleBottom)
        assertThat(bar.bottom).isAtMost(capsuleTop)
        if (layoutDirection == LayoutDirection.Ltr) {
            assertThat(pillBounds.left.value).isAtLeast(SIDE_PANEL_EDGE_DP)
            assertThat(pillBounds.right).isAtMost(myLocation.left)
        } else {
            assertThat(pillBounds.right.value).isAtMost(WINDOW_WIDTH_DP - SIDE_PANEL_EDGE_DP)
            assertThat(pillBounds.left).isAtLeast(myLocation.right)
        }

        pill.performClick()
        assertThat(opened).isEqualTo(1)
    }

    private fun showSidePanelChrome(
        layoutDirection: LayoutDirection,
        scale: MutableStateFlow<MapScaleReading>,
        onOpenAttributionDialog: () -> Unit
    ) {
        val attribution = MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.size(width = WINDOW_WIDTH_DP.dp, height = WINDOW_HEIGHT_DP.dp)) {
                        MapFloatingControls(
                            shellLayout = ShellLayout.SIDE_PANEL,
                            sheetDetent = SheetDetent.PEEK,
                            sheetTopOffsetProvider = { 0f },
                            sidePanelEdge = SIDE_PANEL_EDGE_DP.dp,
                            overlayState = MapOverlayState(attribution = attribution),
                            showAttributionDialog = false,
                            onOpenMapModes = {},
                            onOpenAttributionDialog = onOpenAttributionDialog,
                            onDismissAttributionDialog = {},
                            onOpenUrl = {},
                            isRecordingActive = true,
                            cameraChrome = MapCameraChromeState(scaleFlow = scale),
                            activityChrome = MapActivityChromeState(
                                recordingSessionFlow = MutableStateFlow(
                                    RecordingSessionState(
                                        phase = RecordingPhase.RECORDING,
                                        sessionId = "rec-credits",
                                        sessionStartedAtEpochMillis = 1_781_510_400_000L
                                    )
                                ),
                                recordingStatsFlow = MutableStateFlow(
                                    RecordingStatsSnapshot(distanceMeters = 1_450.0, pointCount = 12)
                                ),
                                recordingElapsedSecondsProvider = { 75.0 },
                                recordingOnTop = false,
                                onOpenActivity = {}
                            )
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val TOUCH_TARGET_DP = 48f
        const val WINDOW_WIDTH_DP = 800f
        const val WINDOW_HEIGHT_DP = 400f
        const val SIDE_PANEL_EDGE_DP = 360f
        const val SETTLE_MILLIS = 500L
    }
}
