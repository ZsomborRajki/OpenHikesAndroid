package app.openhikes.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the search bar leaves alone while the hiker types in it and closes it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
class MapTopSearchBarRecompositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    // Held in a flow, as the shell's ViewModel holds it: reading it is not a read of Compose state.
    private val query = MutableStateFlow("")
    private val isSearchActive = mutableStateOf(false)

    @Test
    fun replacingSelectedTextPreservesTheCursorAndSkipsBothFields() {
        showSearchBar()
        openSearch()
        val searchField = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
        searchField.performTextInput("Talm")
        searchField.performTextInputSelection(TextRange(1, 3))
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertIsDisplayed()

        val runs = runsDuring { searchField.performTextInput("hu") }

        searchField.assertTextContains("Thum")
        searchField.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(3)))
        composeRule.onNodeWithText("Results for Thum").assertIsDisplayed()
        assertThat(runs.filter { "ResultsProbe" in it }).isNotEmpty()
        assertThat(runs.filter { "SearchField" in it }).isEmpty()
    }

    @Test
    fun changingWhetherTheQueryIsEmptyLeavesTheCoveredPillAlone() {
        showSearchBar()
        openSearch()

        val typing = runsDuring {
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextInput("T")
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertIsDisplayed()

        val clearing = runsDuring {
            composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).performClick()
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertIsDisplayed()
        assertThat((typing + clearing).filter { "CollapsedSearchField" in it }).isEmpty()
    }

    @Test
    fun closingGivesThePillItsTagBackWithoutRunningTheResults() {
        showSearchBar()
        openSearch()

        val runs = runsDuring {
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).performClick()
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsDisplayed()
        assertThat(runs.filter { "CollapsedSearchField" in it }).isNotEmpty()
        assertThat(runs.filter { "ResultsProbe" in it }).isEmpty()
        assertThat(runs.filter { "ExpandedSearchField" in it }).isEmpty()
    }

    private fun showSearchBar() {
        val searchQueryState = mutableStateOf("")
        val onQueryChange: (String) -> Unit = {
            query.value = it
            searchQueryState.value = it
        }
        val scope = ShellHomeScope(
            searchQueryState = searchQueryState,
            isSearchActiveState = isSearchActive,
            isSheetCoveringMapState = mutableStateOf(false),
            onSearchQueryChange = onQueryChange,
            onClearSearch = { onQueryChange("") },
            onSearchFocusChanged = {},
            onTopSearchExpandedChange = { isSearchActive.value = it },
            onOpenSettings = {},
            onOpenHike = {},
            onHikeDeleted = {}
        )
        val content = ShellTopSearchContent(results = { ResultsProbe(it) })
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapTopSearchBar(
                    scope = scope,
                    isSearchActive = isSearchActive.value,
                    currentQuery = { query.value },
                    content = content
                )
            }
        }
    }

    private fun openSearch() {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertIsDisplayed()
    }

    private fun runsDuring(action: () -> Unit): List<String> {
        composeRule.waitForIdle()
        return ComposableRunWatch.open("app.openhikes.shell.").use { watch ->
            action()
            composeRule.waitForIdle()
            watch.runs
        }
    }
}

/** Stands in for the results list: reads the query, and is handed the scope its rows call. */
@Composable
private fun ResultsProbe(scope: ShellHomeScope) {
    Text(text = "Results for ${scope.searchQueryState.value}")
}
