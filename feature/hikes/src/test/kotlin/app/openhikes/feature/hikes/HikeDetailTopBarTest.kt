package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.components.SheetContextActions
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Native graphics measures real glyphs, so the header decides where the button goes as on a phone.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class HikeDetailTopBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    /**
     * *Start Hike* is wider than *Pause* and *Resume*, so a name that only just fails to fit beside
     * it would put the button under the name and then, once tapped, beside it. Each prefix of a long
     * name is tried, so whichever one sits on that edge is among them.
     */
    @Test
    fun walkButtonStaysWhereItWasTappedWhateverItsLabel() {
        val words = "Thumsee Ridge Path and Listsee Loop from Bad Reichenhall".split(" ")
        var title by mutableStateOf(words.first())
        var phase by mutableStateOf<TrailWalkPhase?>(null)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.width(411.dp)) {
                    HikeDetailTopBar(
                        uiState = uiState(title = title, phase = phase),
                        sheetActions = SheetContextActions(),
                        onBack = {},
                        onToggleWalk = {}
                    )
                }
            }
        }

        for (count in 1..words.size) {
            title = words.take(count).joinToString(" ")
            phase = null
            val start = walkButton()
            for (next in listOf(TrailWalkPhase.FOLLOWING, TrailWalkPhase.PAUSED)) {
                phase = next
                assertThat(walkButton()).isEqualTo(start)
            }
        }
    }

    private fun walkButton(): DpRect =
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).getUnclippedBoundsInRoot()

    private fun uiState(title: String, phase: TrailWalkPhase?): HikeDetailUiState {
        val hike = Hike(
            id = HikeId("h1"),
            title = title,
            distanceMeters = 850.0,
            durationSeconds = 600.0,
            dateEpochMillis = 1_767_225_600_000L
        )
        return HikeDetailUiState(
            hikeId = hike.id,
            hike = hike,
            isLoaded = true,
            walkSession = if (phase == null) {
                TrailWalkSessionState()
            } else {
                TrailWalkSessionState(walkedHikeId = hike.id, walkedHikeTitle = title, phase = phase)
            }
        )
    }
}
