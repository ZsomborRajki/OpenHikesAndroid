package app.openhikes.core.testing.android

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.model.GeoCoordinate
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
        assertThat(composablesRunByAnEmission { WATZMANN.copy() }).doesNotContain("Summit")
    }

    @Test
    fun aComposableHandedAModelThatChangedRuns() {
        assertThat(composablesRunByAnEmission { WATZMANN.copy(latitude = it.toDouble()) }).contains("Summit")
    }

    private fun composablesRunByAnEmission(model: (Int) -> GeoCoordinate): List<String> {
        composeRule.setContent { Summit(model(emissions.intValue)) }
        composeRule.waitForIdle()
        val watch = ComposableRunWatch.open(PACKAGE)
        emissions.intValue++
        composeRule.waitForIdle()
        watch.close()
        // The content lambda reads the emission, so a run of it shows the emission arrived.
        assertThat(watch.runs).isNotEmpty()
        return watch.runs.map { it.removePrefix(PACKAGE).substringBefore(" (") }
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
