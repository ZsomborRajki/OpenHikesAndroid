package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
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

    @Test
    @Config(qualifiers = "w360dp-h640dp-port")
    fun longNameTakesOneLineAndOpensInFullWhenTapped() {
        val name = "Thumsee, Listsee and Höllenbachalm Loop from Bad Reichenhall"
        showTopBar { uiState(title = name, phase = null) }

        val title = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_TITLE).assertTextEquals(name)
        val layouts = mutableListOf<TextLayoutResult>()
        title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertThat(layouts.single().lineCount).isEqualTo(1)
        assertThat(layouts.single().isLineEllipsized(0)).isTrue()
        title.performClick()
        composeRule.onNode(hasText(name) and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "fr-rFR-w320dp-h640dp-port")
    fun aWideWalkButtonLeavesRoomToTapTheShortenedName() {
        showTopBar { uiState(title = "Boucle du lac de Thumsee au départ de Bad Reichenhall", phase = null) }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_TITLE)
            .assertHasClickAction()
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).assertIsDisplayed()
    }

    /** The walk button should stay put both beside a short name and beside a shortened one. */
    @Test
    fun walkButtonStaysWhereItWasTappedWhateverItsLabel() {
        val words = "Thumsee Ridge Path and Listsee Loop from Bad Reichenhall".split(" ")
        var title by mutableStateOf(words.first())
        var phase by mutableStateOf<TrailWalkPhase?>(null)
        showTopBar { uiState(title = title, phase = phase) }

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

    private fun showTopBar(state: () -> HikeDetailUiState) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeDetailTopBar(
                    uiState = state(),
                    sheetActions = SheetContextActions(),
                    onBack = {},
                    onToggleWalk = {}
                )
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
