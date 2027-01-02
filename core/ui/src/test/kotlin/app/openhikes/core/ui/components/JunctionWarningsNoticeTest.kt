package app.openhikes.core.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.height
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JunctionWarningsNoticeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun unsupportedSpeechLanguageShowsNoticeWithoutRetryButton() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                JunctionWarningsNotice(
                    speechStatus = JunctionSpeechStatus.UNSUPPORTED_LANGUAGE,
                    coverage = TrailJunctionCoverage.NONE,
                    onRetrySpeech = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_UNAVAILABLE).assertIsDisplayed()
        composeRule.onNodeWithText("Spoken warnings aren’t available in this language.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_RETRY).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_COVERAGE_NOTICE).assertDoesNotExist()
    }

    @Test
    fun failedSpeechShowsRetryControlThatInvokesCallbackAndRespectsLargeFontScale() {
        var retryCalls = 0
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = LARGE_FONT_SCALE)
            ) {
                OpenHikesTheme(dynamicColor = false) {
                    JunctionWarningsNotice(
                        speechStatus = JunctionSpeechStatus.FAILED,
                        coverage = TrailJunctionCoverage.UNKNOWN,
                        onRetrySpeech = { retryCalls += 1 }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Spoken warnings aren’t available right now.").assertIsDisplayed()
        val retryNode = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_RETRY)
        retryNode.assertIsDisplayed()
        assertThat(retryNode.getUnclippedBoundsInRoot().height.value).isAtLeast(MIN_TOUCH_TARGET_DP)
        retryNode.performClick()
        assertThat(retryCalls).isEqualTo(1)
    }

    @Test
    fun missingTrailDataIsToldWhileTheVoiceWorks() {
        var coverage by mutableStateOf(TrailJunctionCoverage.NONE)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                JunctionWarningsNotice(
                    speechStatus = JunctionSpeechStatus.READY,
                    coverage = coverage,
                    onRetrySpeech = {}
                )
            }
        }

        composeRule.onNodeWithText("No trail data for this trail yet, so junctions won’t be announced.")
            .assertIsDisplayed()
        coverage = TrailJunctionCoverage.PARTIAL
        composeRule.onNodeWithText("Part of this trail has no trail data yet, so junctions there won’t be announced.")
            .assertIsDisplayed()
        coverage = TrailJunctionCoverage.COMPLETE
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_COVERAGE_NOTICE).assertDoesNotExist()
    }

    private companion object {
        const val MIN_TOUCH_TARGET_DP = 48f
        const val LARGE_FONT_SCALE = 2.0f
    }
}
