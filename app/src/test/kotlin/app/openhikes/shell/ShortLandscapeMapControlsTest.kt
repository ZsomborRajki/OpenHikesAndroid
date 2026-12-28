package app.openhikes.shell

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w640dp-h320dp-land-mdpi")
class ShortLandscapeMapControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val rotated = MutableStateFlow(false)
    private lateinit var insetsView: View
    private val activeWalk = TrailWalkSessionState(
        walkedHikeId = HikeId("trail"),
        walkStartedAtEpochMillis = 42L,
        phase = TrailWalkPhase.FOLLOWING,
        isLocationConfirmed = true,
        isJunctionWarningsOffered = true
    )
    private val taps = mutableListOf<String>()

    @Test
    fun blankSpaceBesideTheButtonsStillBelongsToTheMap() {
        showControls()
        rotated.value = true
        composeRule.onRoot().performTouchInput { click(Offset(390f, 130f)) }
        assertThat(taps).containsExactly("map")
    }

    @Test
    fun turningTheMapKeepsLocationAndRecordReachable() {
        showControls()
        val northUp = location().assertIsDisplayed().getUnclippedBoundsInRoot()
        assertThat(northUp.right).isEqualTo(624.dp)
        rotated.value = true
        assertControlsFit()
        location().performTouchInput { click() }
        record().performTouchInput { click() }
        assertThat(taps).containsExactly("location", "record")
        rotated.value = false
        assertThat(location().getUnclippedBoundsInRoot()).isEqualTo(northUp)
    }

    @Test
    fun aWalkWithLargeTextAndSystemBarsKeepsAllActionsClearOfCreditsAndToolbar() {
        showControls(
            fontScale = 2f,
            walk = activeWalk
        )
        applyBars()
        rotated.value = true
        assertControlsFit(walking = true)
        warnings().performTouchInput { click() }
        location().performTouchInput { click() }
        record().performTouchInput { click() }
        assertThat(taps).containsExactly("warnings", "location", "record")
    }

    @Test
    fun shortWindowKeepsWalkButtonsAboveNavigationAndBelowStatus() {
        checkSmallWindow(width = 640, height = 240)
    }

    @Test
    fun narrowSplitKeepsCreditsWalkAndSearchReachable() {
        checkSmallWindow(width = 320, height = 320, trailingBar = 0)
    }

    @Test
    fun evenShorterRightToLeftWindowCanScrollEveryControlIntoView() {
        checkSmallWindow(width = 640, height = 200, rtl = true)
    }

    @Test
    @Config(qualifiers = "w640dp-h480dp-land-mdpi")
    fun northUpWalkBesideNavigationBarKeepsFullTouchTargets() {
        checkNorthUpWalk(width = 280, left = 0)
    }

    @Test
    @Config(qualifiers = "w640dp-h480dp-land-mdpi")
    fun northUpWalkBetweenSideInsetsKeepsFullTouchTargets() {
        checkNorthUpWalk(width = 320, left = 32)
    }

    @Test
    @Config(qualifiers = "w640dp-h480dp-land-mdpi")
    fun narrowWalkSharesOneLaneBesideNavigationBar() {
        checkSmallWindow(width = 220, height = 400, trailingBar = 48)
        composeRule.onRoot().performTouchInput { click(Offset(78f, 130f)) }
        assertThat(taps.last()).isEqualTo("map")
    }

    @Test
    @Config(qualifiers = "w640dp-h480dp-land-mdpi")
    fun rightToLeftWalkCanUseTheLastButtonWidth() {
        checkSmallWindow(width = 134, height = 400, rtl = true, trailingBar = 48)
    }

    private fun checkNorthUpWalk(width: Int, left: Int) {
        val available = (width - left - 48).dp - SidePanelOuterPadding * 2
        val panel = left.dp + SidePanelOuterPadding + calculateSidePanelWidth(available)
        showControls(walk = activeWalk, width = width, height = 400, panel = panel)
        applyBars(left, right = 48, bottom = 0)
        listOf(
            OpenHikesTestTags.ACTIVITY_CAPSULE_STOP,
            OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE,
            OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS,
            OpenHikesTestTags.MAP_ATTRIBUTION
        ).forEach { tag ->
            val rect = composeRule.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertThat(rect.width).isAtLeast(48.dp)
            assertThat(rect.height).isAtLeast(48.dp)
            assertThat(rect.left).isAtLeast(panel.value.toInt().dp)
            assertThat(rect.right).isAtMost((width - 48).dp)
        }
    }

    private fun checkSmallWindow(width: Int, height: Int, rtl: Boolean = false, trailingBar: Int = 32) {
        val available = (width - trailingBar).dp - SidePanelOuterPadding * 2
        val panel = SidePanelOuterPadding + calculateSidePanelWidth(available)
        showControls(
            fontScale = 2f,
            walk = activeWalk,
            width = width,
            height = height,
            rtl = rtl,
            showSearch = true,
            panel = panel
        )
        val leftBar = if (rtl) trailingBar else 0
        val rightBar = if (rtl) 0 else trailingBar
        applyBars(leftBar, rightBar)
        rotated.value = true
        val tags = listOf(
            OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON,
            OpenHikesTestTags.MAP_MY_LOCATION_BUTTON,
            OpenHikesTestTags.RECORD_BUTTON,
            OpenHikesTestTags.MAP_ATTRIBUTION,
            OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS,
            OpenHikesTestTags.ACTIVITY_CAPSULE_STOP,
            OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE,
            OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON,
            OpenHikesTestTags.MAP_ZOOM_OUT_BUTTON,
            OpenHikesTestTags.MAP_ZOOM_IN_BUTTON,
            OpenHikesTestTags.MAP_RESET_NORTH_BUTTON,
            OpenHikesTestTags.MAP_MODES_BUTTON
        )
        tags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            val clipped = node.fetchSemanticsNode().boundsInRoot
            if (clipped.height < node.getUnclippedBoundsInRoot().height.value) node.performScrollTo()
            assertThat(node.fetchSemanticsNode().boundsInRoot.width).isAtLeast(48f)
            assertThat(node.fetchSemanticsNode().boundsInRoot.height).isAtLeast(48f)
            val rect = node.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertThat(rect.width).isAtLeast(48.dp)
            assertThat(rect.height).isAtLeast(48.dp)
            assertThat(rect.top).isAtLeast(24.dp)
            assertThat(rect.bottom).isAtMost((height - 48).dp)
            assertThat(rect.left).isAtLeast(if (rtl) leftBar.dp else panel.value.toInt().dp)
            val rightEdge = if (rtl) width - panel.value.toInt() else width - rightBar
            assertThat(rect.right).isAtMost(rightEdge.dp)
            node.performTouchInput { click() }
            tags.filter { it != tag }.forEach { otherTag ->
                val other = composeRule.onNodeWithTag(otherTag).getUnclippedBoundsInRoot()
                assertThat(
                    rect.left >= other.right ||
                        rect.right <= other.left ||
                        rect.top >= other.bottom ||
                        rect.bottom <= other.top
                ).isTrue()
            }
        }
        assertThat(taps).containsExactly(
            "warnings", "location", "record", "credits", "status", "stop", "pause", "search",
            "zoom out", "zoom in", "north", "modes"
        ).inOrder()
    }

    private fun applyBars(left: Int = 0, right: Int = 32, bottom: Int = 48) {
        composeRule.runOnIdle {
            insetsView.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, 24, 0, 0))
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(left, 0, right, bottom))
                    .build()
            )
        }
    }

    private fun showControls(
        fontScale: Float = 1f,
        walk: TrailWalkSessionState = TrailWalkSessionState(),
        width: Int = 640,
        height: Int = 320,
        rtl: Boolean = false,
        showSearch: Boolean = false,
        panel: Dp = 272.dp
    ) {
        composeRule.setContent {
            val view = LocalView.current
            SideEffect { insetsView = view }
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            ) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.fillMaxSize().clickable { taps.add("map") })
                    MapFloatingControls(
                        shellLayout = ShellLayout.SIDE_PANEL,
                        sheetDetent = SheetDetent.PEEK,
                        sheetTopOffsetProvider = { 0f },
                        sidePanelEdge = panel,
                        modifier = Modifier.size(width.dp, height.dp),
                        placesChrome = MapPlacesChromeState {
                            MapSearchAreaPillState(isVisible = showSearch, onSearchArea = { taps.add("search") })
                        },
                        overlayState = MapOverlayState(),
                        showAttributionDialog = false,
                        onOpenMapModes = { taps.add("modes") },
                        onOpenAttributionDialog = { taps.add("credits") },
                        onDismissAttributionDialog = {},
                        onOpenUrl = {},
                        isOnHome = true,
                        cameraChrome = MapCameraChromeState(
                            isRotatedFlow = rotated,
                            bearingFlow = MutableStateFlow(120.0),
                            onZoomOut = { taps.add("zoom out") },
                            onZoomIn = { taps.add("zoom in") },
                            onResetNorth = { taps.add("north") }
                        ),
                        activityChrome = MapActivityChromeState(
                            walkSession = walk,
                            onStop = { taps.add("stop") },
                            onTogglePause = { taps.add("pause") },
                            onOpenActivity = { taps.add("status") },
                            onToggleJunctionWarnings = { taps.add("warnings") }
                        ),
                        myLocationChrome = MapMyLocationChromeState(onTap = { taps.add("location") }),
                        onOpenRecording = { taps.add("record") }
                    )
                }
            }
        }
    }

    private fun location() = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)

    private fun record() = composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON)

    private fun warnings() = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON)

    private fun assertControlsFit(walking: Boolean = false) {
        val controls = buildList {
            add(location())
            add(record())
            add(composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION))
            add(composeRule.onNodeWithTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON))
            add(composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON))
            add(composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ZOOM_IN_BUTTON))
            add(composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ZOOM_OUT_BUTTON))
            if (walking) {
                add(warnings())
                add(composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS))
                add(composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP))
                add(composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE))
            }
        }.map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
        controls.forEachIndexed { index, rect ->
            assertThat(rect.width).isAtLeast(48.dp)
            assertThat(rect.height).isAtLeast(48.dp)
            assertThat(rect.left).isAtLeast(272.dp)
            assertThat(rect.top).isAtLeast(if (walking) 24.dp else 0.dp)
            assertThat(rect.right).isAtMost(if (walking) 608.dp else 640.dp)
            assertThat(rect.bottom).isAtMost(if (walking) 272.dp else 320.dp)
            for (other in controls.take(index)) {
                assertThat(
                    rect.left >= other.right ||
                        rect.right <= other.left ||
                        rect.top >= other.bottom ||
                        rect.bottom <= other.top
                ).isTrue()
            }
        }
    }
}
