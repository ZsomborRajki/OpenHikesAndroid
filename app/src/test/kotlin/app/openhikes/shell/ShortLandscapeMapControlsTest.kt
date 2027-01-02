package app.openhikes.shell

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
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
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w640dp-h320dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShortLandscapeMapControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val scale = MutableStateFlow(MapScaleBarPolicy.reading(latitude = 47.0, zoom = 12.0))
    private val rotated = MutableStateFlow(false)
    private lateinit var insetsView: View
    private val activeWalk = TrailWalkSessionState(
        walkedHikeId = HikeId("trail"),
        walkStartedAtEpochMillis = 42L,
        phase = TrailWalkPhase.FOLLOWING,
        isLocationConfirmed = true,
        isJunctionWarningsOffered = true
    )
    private val walkControls = listOf(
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

    @Test
    fun lastButtonWidthLeavesRoomToTapAndPanTheMap() {
        showControls(width = 134, height = 240, rtl = true, panel = 38.dp)
        applyBars(left = 48, right = 0)
        composeRule.onRoot().performTouchInput {
            click(Offset(72f, 120f))
            longClick(Offset(72f, 120f))
            swipe(Offset(72f, 120f), Offset(72f, 45f))
        }
        assertThat(taps).containsExactly("map", "hold", "pan").inOrder()
    }

    @Test
    fun twoTargetsHighStillLeavesRoomForMapGestures() {
        checkMapGestures(height = 168)
    }

    @Test
    fun onePixelAboveTwoTargetsStillLeavesRoomForMapGestures() {
        checkMapGestures(height = 169)
    }

    private fun checkMapGestures(height: Int) {
        showControls(width = 134, height = height, rtl = true, panel = 38.dp)
        applyBars(left = 48, right = 0)
        composeRule.onRoot().performTouchInput {
            click(Offset(72f, 96f))
            longClick(Offset(72f, 96f))
            swipe(Offset(72f, 96f), Offset(72f, 35f))
        }
        assertThat(taps).containsExactly("map", "hold", "pan").inOrder()
    }

    @Test
    fun compassComingAndGoingKeepsTheScaleUntilTheOriginalZoomExpires() {
        showControls()
        composeRule.mainClock.autoAdvance = false
        val bar = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
        scale.value = MapScaleBarPolicy.reading(latitude = 47.0, zoom = 13.0)
        composeRule.mainClock.advanceTimeBy(1_000)
        bar.assertIsDisplayed()

        rotated.value = true
        composeRule.mainClock.advanceTimeBy(200)
        bar.assertIsDisplayed()
        rotated.value = false
        composeRule.mainClock.advanceTimeBy(200)
        bar.assertIsDisplayed()

        // Allow the original fade to finish, still inside a fresh linger from either turn.
        composeRule.mainClock.advanceTimeBy(900)
        bar.assertDoesNotExist()
    }

    @Test
    fun compassAppearingDuringTheScaleFadeLetsItFinish() {
        showControls()
        composeRule.mainClock.autoAdvance = false
        val bar = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR)
        scale.value = MapScaleBarPolicy.reading(latitude = 47.0, zoom = 13.0)
        composeRule.mainClock.advanceTimeBy(MAP_SCALE_BAR_LINGER_MILLIS + 100)
        bar.assertIsDisplayed()

        rotated.value = true
        composeRule.mainClock.advanceTimeBy(64)
        bar.assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(500)
        bar.assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w640dp-h384dp-land-mdpi")
    fun zoomInTheSameFrameAsTheCompassAppearsShowsTheScale() {
        showControls(height = 384)
        applyBars(right = 0)
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            rotated.value = true
            scale.value = MapScaleBarPolicy.reading(latitude = 47.0, zoom = 13.0)
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR).assertIsDisplayed()
    }

    @Test
    fun zoomDuringAWalkShowsTheScaleClearOfTheControlsAndPassesTapsToTheMap() {
        checkScaleDuringWalk(height = 200)
    }

    @Test
    fun scaleBetweenTheWalkAndCreditsAlsoLeavesTheMapInteractive() {
        checkScaleDuringWalk(height = 240)
    }

    private fun checkScaleDuringWalk(height: Int) {
        showControls(fontScale = 2f, walk = activeWalk, height = height, panel = 257.dp, showSearch = true)
        applyBars()
        rotated.value = true
        val controls = walkControls.associateWith { composeRule.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
        scale.value = MapScaleBarPolicy.reading(latitude = 47.0, zoom = 13.0)
        composeRule.mainClock.advanceTimeBy(500)
        val bar = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SCALE_BAR).assertIsDisplayed()
        val bounds = bar.fetchSemanticsNode().boundsInRoot
        assertThat(bounds.height).isEqualTo(bar.getUnclippedBoundsInRoot().height.value)
        assertThat(bounds.height).isAtLeast(40f)
        assertThat(bounds.top).isAtLeast(24f)
        assertThat(bounds.bottom).isAtMost(height - 48f)
        controls.forEach { (tag, before) ->
            assertThat(composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot).isEqualTo(before)
            if (!before.isEmpty) assertThat(bounds.overlaps(before)).isFalse()
        }
        bar.performTouchInput { click() }
        assertThat(taps).containsExactly("map")
    }

    @Test
    fun lastButtonWidthKeepsCreditsVisibleThroughoutAWalk() {
        checkSmallWindow(width = 134, height = 240, rtl = true, trailingBar = 48)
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
        val credits = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION)
        val pinned = credits.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertThat(pinned.height).isAtLeast(48f)
        val tags = walkControls
        tags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            val clipped = node.fetchSemanticsNode().boundsInRoot
            if (clipped.height < node.getUnclippedBoundsInRoot().height.value) node.performScrollTo()
            // A two-line, 200% label can exceed the viewport. The visible touch target
            // must still fit in full above the navigation bar and below the status bar.
            val target = node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertThat(target.width).isAtLeast(48f)
            assertThat(target.height).isAtLeast(48f)
            assertThat(target.top).isAtLeast(24f)
            assertThat(target.bottom).isAtMost(height - 48f)
            assertThat(target.left).isAtLeast(if (rtl) leftBar.toFloat() else panel.value.toInt().toFloat())
            val rightEdge = if (rtl) width - panel.value.toInt() else width - rightBar
            assertThat(target.right).isAtMost(rightEdge.toFloat())
            node.performTouchInput { click() }
            assertThat(credits.fetchSemanticsNode().boundsInRoot).isEqualTo(pinned)
            tags.filter { it != tag }.forEach { otherTag ->
                // Off-screen controls can lie behind pinned credits, but their visible targets never overlap.
                val other = composeRule.onNodeWithTag(otherTag).fetchSemanticsNode().boundsInRoot
                assertThat(target.overlaps(other)).isFalse()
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
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .combinedClickable(
                                onLongClick = { taps.add("hold") },
                                onClick = { taps.add("map") }
                            )
                            .pointerInput(Unit) {
                                detectDragGestures(onDragStart = { taps.add("pan") }) { _, _ -> }
                            }
                    )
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
                            scaleFlow = scale,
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
