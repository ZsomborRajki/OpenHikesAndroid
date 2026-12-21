package app.openhikes.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w560dp-h891dp-port")
class HomeChipRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lastChipAcceptsTapsInItsPaddingAndLeavesTheMapBesideItTappable() {
        var mapTaps = 0
        var offlineMapsTaps = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.size(width = 560.dp, height = 400.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(MAP_TAG)
                            .clickable { mapTaps++ }
                    )
                    HomeChipRow(
                        chips = HomeChipsState(onOpenOfflineMaps = { offlineMapsTaps++ }),
                        floatsOverMap = true,
                        contentPadding = HomeChipRowOverMapPadding
                    )
                }
            }
        }

        val lastChip = composeRule.onNodeWithTag(OpenHikesTestTags.HOME_OFFLINE_MAPS_CHIP).getUnclippedBoundsInRoot()
        assertThat(lastChip.right.value).isLessThan(MAP_WIDTH_DP - EMPTY_BAND_DP)
        val besideLastChip = Offset(
            x = (lastChip.right.value + EMPTY_BAND_DP / 2) * composeRule.density.density,
            y = ((lastChip.top + lastChip.bottom) / 2).value * composeRule.density.density
        )
        composeRule.onNodeWithTag(MAP_TAG).performTouchInput { click(besideLastChip) }
        // Just inside the 48dp touch target, above the visible 36dp pill.
        composeRule.onNodeWithTag(OpenHikesTestTags.HOME_OFFLINE_MAPS_CHIP)
            .performTouchInput { click(Offset(center.x, 2.dp.toPx())) }

        composeRule.runOnIdle {
            assertThat(mapTaps).isEqualTo(1)
            assertThat(offlineMapsTaps).isEqualTo(1)
        }
    }

    private companion object {
        const val MAP_TAG = "test-map"
        const val MAP_WIDTH_DP = 560f
        const val EMPTY_BAND_DP = 48f
    }
}
