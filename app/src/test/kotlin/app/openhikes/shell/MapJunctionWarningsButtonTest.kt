package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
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
@Config(sdk = [36], qualifiers = "w360dp-h600dp-port")
class MapJunctionWarningsButtonTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aRisingSheetLeavesTheToolbarClearAndLoweringItRestoresTheButton() {
        var sheetTop by mutableStateOf(400.dp)
        var dimmed by mutableStateOf(false)
        val session = TrailWalkSessionState(
            walkedHikeId = HikeId("trail"),
            walkStartedAtEpochMillis = 42L,
            phase = TrailWalkPhase.PAUSED,
            isJunctionWarningsOffered = true
        )
        composeRule.setContent {
            val density = LocalDensity.current
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.size(360.dp, 600.dp)) {
                    MapFloatingControls(
                        shellLayout = ShellLayout.BOTTOM_SHEET,
                        sheetDetent = SheetDetent.HALF,
                        sheetTopOffsetProvider = { with(density) { sheetTop.toPx() } },
                        sidePanelEdge = 0.dp,
                        overlayState = MapOverlayState(),
                        showAttributionDialog = false,
                        onOpenMapModes = {},
                        onOpenAttributionDialog = {},
                        onDismissAttributionDialog = {},
                        onOpenUrl = {},
                        isDimmed = dimmed,
                        activityChrome = MapActivityChromeState(walkSession = session, hikeOnTop = session.walkedHikeId)
                    )
                }
            }
        }

        val warnings = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON)
        warnings.assertIsDisplayed()
        sheetTop = 168.dp
        warnings.assertIsNotDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).assertIsDisplayed()
        sheetTop = 400.dp
        warnings.assertIsDisplayed()
        dimmed = true
        warnings.assertDoesNotExist()
    }

    @Test
    fun aSaveFailureCanBeRetriedOrDismissedWithoutAnOpenHikePage() {
        val failed = MutableStateFlow(false)
        var retries = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                JunctionWarningsSaveError(
                    failed = failed,
                    onRetry = {
                        retries++
                        failed.value = false
                    },
                    onDismiss = { failed.value = false }
                )
            }
        }

        val message = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SAVE_ERROR)
        message.assertDoesNotExist()
        failed.value = true
        message.assertIsDisplayed()
        composeRule.onNodeWithText("Couldn’t save “Junction Warnings”. Check available storage and try again.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SAVE_RETRY).performClick()
        message.assertDoesNotExist()
        failed.value = true
        composeRule.onNodeWithText("Dismiss").performClick()
        message.assertDoesNotExist()
        assertThat(retries).isEqualTo(1)
    }
}
