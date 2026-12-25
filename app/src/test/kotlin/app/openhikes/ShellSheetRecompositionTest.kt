package app.openhikes

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What happens over the map leaves the sheet alone, and typing a search leaves the shell alone. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class ShellSheetRecompositionTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun openingTheMapCreditsRunsTheChromeButNotTheSheet() {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).assertExists()

        val runs = shellRunsDuring {
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG))
        }

        assertThat(runs.of("MapFloatingControls")).isNotEmpty()
        assertThat(runs.of("MapBottomSheet")).isEmpty()
        assertThat(runs.of("SheetDragHandle")).isEmpty()
        assertThat(runs.of("PhotoCaptureHost")).isEmpty()
        assertThat(runs.of("ShellWalkDialogs")).isEmpty()
        assertThat(runs.of("ShellActivityCapsuleDialogs")).isEmpty()
    }

    @Test
    fun typingAnotherLetterOfASearchDoesNotRunTheShell() {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextInput("Thum")
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK))

        val runs = shellRunsDuring {
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextInput("see")
        }

        assertThat(runs.of("ShellBackHandlers")).isNotEmpty()
        assertThat(runs.of("OpenHikesShellContent")).isEmpty()
        assertThat(runs.of("OpenHikesShellStage")).isEmpty()
    }

    private fun shellRunsDuring(action: () -> Unit): List<String> {
        composeRule.waitForIdle()
        return ComposableRunWatch.open(SHELL_PACKAGE).use { watch ->
            action()
            composeRule.waitForIdle()
            watch.runs
        }
    }

    /** The runs of [function] and of the content lambdas written in it. */
    private fun List<String>.of(function: String): List<String> = filter { run ->
        run.startsWith("$SHELL_PACKAGE$function ") || run.startsWith("$SHELL_PACKAGE$function.")
    }

    private companion object {
        const val SHELL_PACKAGE = "app.openhikes.shell."
    }
}
