package app.openhikes.feature.recording

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.testing.android.assertWordsAreWhole
import app.openhikes.core.testing.android.textLayout
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The speeds and the accuracy of a recording are read whole beside or under their labels at large text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: the label has to fill the row.
class RecordingStatsLargeTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-port", fontScale = 2f)
    fun theFiguresAreWholeInGerman() = assertFiguresAreWhole()

    @Test
    @Config(qualifiers = "uk-w360dp-h800dp-port", fontScale = 2f)
    fun theFiguresAreWholeInUkrainian() = assertFiguresAreWhole()

    /** Android does not end a line after the hyphen of *GPS-nauwkeurigheid*. */
    @Test
    @Config(qualifiers = "nl-w360dp-h800dp-port", fontScale = 2f)
    fun theFiguresAreWholeInDutch() = assertFiguresAreWhole()

    private fun assertFiguresAreWhole() {
        val stats = RecordingStatsSnapshot(
            distanceMeters = 5_200.0,
            averageSpeedMps = AVERAGE_MPS,
            recentSpeedMps = RECENT_MPS,
            horizontalAccuracyMeters = ACCURACY_METERS
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    RecordingStatsSection(
                        phase = RecordingPhase.RECORDING,
                        statsFlow = MutableStateFlow(stats),
                        distanceUnit = DistanceUnit.METRIC,
                        elapsedSecondsProvider = { 3_600.0 }
                    )
                }
            }
        }

        assertRow(
            OpenHikesTestTags.RECORDING_AVG_SPEED_ROW,
            R.string.recording_stat_avg_speed,
            HikeMetricsFormatter.formatSpeed(AVERAGE_MPS, DistanceUnit.METRIC)
        )
        assertRow(
            OpenHikesTestTags.RECORDING_CURRENT_SPEED_ROW,
            R.string.recording_stat_current_speed,
            HikeMetricsFormatter.formatSpeed(RECENT_MPS, DistanceUnit.METRIC)
        )
        assertRow(
            OpenHikesTestTags.RECORDING_ACCURACY_ROW,
            R.string.recording_stat_accuracy,
            HikeMetricsFormatter.formatAccuracy(ACCURACY_METERS, DistanceUnit.METRIC)
        )
    }

    private fun assertRow(tag: String, label: Int, figure: String) {
        textIn(tag, RuntimeEnvironment.getApplication().getString(label)).assertWordsAreWhole()
        val lines = textIn(tag, figure).assertWordsAreWhole().textLayout().lineCount
        assertWithMessage("lines of $figure").that(lines).isEqualTo(1)
    }

    private fun textIn(tag: String, text: String): SemanticsNodeInteraction = composeRule
        .onNode(hasText(text) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
        .performScrollTo()
        .assertIsDisplayed()

    private companion object {
        const val AVERAGE_MPS = 1.3
        const val RECENT_MPS = 1.5
        const val ACCURACY_METERS = 12.0
    }
}
