package app.openhikes.core.testing.android

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RecordingTraceBuilder
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Holds `config/compose/stability.conf` to what it is for. */
@RunWith(RobolectricTestRunner::class)
class CoreModelStabilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val emissions = mutableIntStateOf(0)

    @Test
    fun aComposableHandedAnEqualCopyOfAModelIsSkipped() {
        assertThat(composablesRunByAnEmission { Summit(WATZMANN.copy()) }).doesNotContain("Summit")
    }

    @Test
    fun aComposableHandedAModelThatChangedRuns() {
        assertThat(composablesRunByAnEmission { Summit(WATZMANN.copy(latitude = it.toDouble())) }).contains("Summit")
    }

    @Test
    fun aFreshLibraryQuerySkipsEqualSummariesButShowsARename() {
        val hike = HikeSummary(
            id = HikeId("h1"),
            title = "Thumsee",
            distanceMeters = 1_500.0,
            dateEpochMillis = 0L
        )
        val runs = composablesRunByAnEmission { emission ->
            HikeName(hike.copy(customName = if (emission > 1) "Lake loop" else null))
        }
        assertThat(runs).doesNotContain("HikeName")
        composeRule.onNodeWithText("Thumsee").assertIsDisplayed()

        composeRule.runOnIdle { emissions.intValue++ }

        composeRule.onNodeWithText("Lake loop").assertIsDisplayed()
    }

    @Test
    fun equalTracesCanHaveDifferentGeometryRepresentations() {
        val flat = RecordingTraceSnapshot()
        val chunked = RecordingTraceBuilder().snapshot(hikeId = null)
        assertThat(flat).isEqualTo(chunked)
        composeRule.setContent { TraceRepresentation(if (emissions.intValue == 0) flat else chunked) }
        composeRule.onNodeWithText("Flat trace").assertIsDisplayed()

        composeRule.runOnIdle { emissions.intValue++ }

        composeRule.onNodeWithText("Chunked trace").assertIsDisplayed()
    }

    private fun composablesRunByAnEmission(content: @Composable (Int) -> Unit): List<String> {
        composeRule.setContent { content(emissions.intValue) }
        composeRule.waitForIdle()
        val runs = ComposableRunWatch.open(PACKAGE).use { watch ->
            composeRule.runOnIdle { emissions.intValue++ }
            composeRule.waitForIdle()
            watch.runs
        }
        // The content lambda reads the emission, so a run of it shows the emission arrived.
        assertThat(runs).isNotEmpty()
        return runs.map { it.removePrefix(PACKAGE).substringBefore(" (") }
    }

    private companion object {
        const val PACKAGE = "app.openhikes.core.testing.android."
        val WATZMANN = GeoCoordinate(latitude = 47.5546, longitude = 12.9225)
    }
}

@Composable
private fun Summit(at: GeoCoordinate) {
    BasicText("${at.latitude}, ${at.longitude}")
}

@Composable
private fun HikeName(hike: HikeSummary) {
    BasicText(hike.displayTitle)
}

@Composable
private fun TraceRepresentation(trace: RecordingTraceSnapshot) {
    BasicText(if (trace.isRevisioned) "Chunked trace" else "Flat trace")
}
