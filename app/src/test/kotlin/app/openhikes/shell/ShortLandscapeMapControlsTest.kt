package app.openhikes.shell

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.MapOverlayState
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
    private val taps = mutableListOf<String>()

    @Test
    fun turningTheMapKeepsLocationAndRecordReachable() {
        showControls()
        location().assertIsDisplayed()
        rotated.value = true
        assertControlsFit()
        location().performTouchInput { click() }
        record().performTouchInput { click() }
        assertThat(taps).containsExactly("location", "record")
    }

    @Test
    fun aWalkWithLargeTextAndSystemBarsKeepsAllActionsClearOfCreditsAndToolbar() {
        showControls(
            fontScale = 2f,
            walk = TrailWalkSessionState(
                walkedHikeId = HikeId("trail"),
                walkStartedAtEpochMillis = 42L,
                phase = TrailWalkPhase.FOLLOWING,
                isLocationConfirmed = true,
                isJunctionWarningsOffered = true
            )
        )
        composeRule.runOnIdle {
            insetsView.dispatchApplyWindowInsets(
                WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, 24, 0, 0))
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 32, 48))
                    .build()
            )
        }
        rotated.value = true
        assertControlsFit(walking = true)
        warnings().performTouchInput { click() }
        location().performTouchInput { click() }
        record().performTouchInput { click() }
        assertThat(taps).containsExactly("warnings", "location", "record")
    }

    private fun showControls(fontScale: Float = 1f, walk: TrailWalkSessionState = TrailWalkSessionState()) {
        composeRule.setContent {
            val view = LocalView.current
            SideEffect { insetsView = view }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                OpenHikesTheme(dynamicColor = false) {
                    MapFloatingControls(
                        shellLayout = ShellLayout.SIDE_PANEL,
                        sheetDetent = SheetDetent.PEEK,
                        sheetTopOffsetProvider = { 0f },
                        sidePanelEdge = 272.dp,
                        overlayState = MapOverlayState(),
                        showAttributionDialog = false,
                        onOpenMapModes = {},
                        onOpenAttributionDialog = {},
                        onDismissAttributionDialog = {},
                        onOpenUrl = {},
                        isOnHome = true,
                        cameraChrome = MapCameraChromeState(
                            isRotatedFlow = rotated,
                            bearingFlow = MutableStateFlow(120.0)
                        ),
                        activityChrome = MapActivityChromeState(
                            walkSession = walk,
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
