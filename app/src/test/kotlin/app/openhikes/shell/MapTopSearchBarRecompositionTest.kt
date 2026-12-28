package app.openhikes.shell

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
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
import androidx.compose.ui.text.AnnotatedString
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

    private lateinit var fieldState: TextFieldState
    private lateinit var resultsScope: ShellHomeScope
    private lateinit var submitResult: () -> Unit
    private var submitted: String? = null

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun submittingImmediatelyAfterUndoUsesTheRestoredQuery() {
        showSearchBar()
        openSearch()
        composeRule.runOnIdle { resultsScope.onSearchQueryChange("Rid") }
        val field = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
        field.performTextInput("ge")
        val submit = field.fetchSemanticsNode().config[SemanticsActions.OnImeAction]

        composeRule.runOnIdle {
            fieldState.undoState.undo()
            assertThat(fieldState.text.toString()).isEqualTo("Rid")
            submit.action?.invoke()
            assertThat(submitted).isEqualTo("Rid")
        }
        composeRule.runOnIdle {
            fieldState.undoState.redo()
            submitResult()
            assertThat(submitted).isEqualTo("Ridge")
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun clearAfterUndoDiscardsThePendingQuery() {
        showSearchBar()
        openSearch()
        val field = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
        composeRule.runOnIdle { resultsScope.onSearchQueryChange("Rid") }
        field.performTextInput("ge")
        composeRule.onNodeWithText("Results for Ridge").assertIsDisplayed()
        val clear = composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON)
            .fetchSemanticsNode().config[SemanticsActions.OnClick]

        composeRule.runOnIdle {
            fieldState.undoState.undo()
            assertThat(fieldState.text.toString()).isEqualTo("Rid")
            clear.action?.invoke()
            assertThat(fieldState.text.toString()).isEmpty()
        }

        composeRule.onNodeWithText("Results for ").assertIsDisplayed()
        assertThat(query.value).isEmpty()
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
    }

    @Test
    fun choosingAPlaceAfterUndoReplacesThePendingQuery() = chooseAfterUndo("Ridge Lake")

    @Test
    fun choosingThePreviousQueryAfterUndoRestoresIt() = chooseAfterUndo("Ridge")

    @OptIn(ExperimentalFoundationApi::class)
    private fun chooseAfterUndo(title: String) {
        showSearchBar()
        openSearch()
        composeRule.runOnIdle { resultsScope.onSearchQueryChange("Rid") }
        val field = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
        field.performTextInput("ge")
        composeRule.onNodeWithText("Results for Ridge").assertIsDisplayed()

        composeRule.runOnIdle {
            fieldState.undoState.undo()
            assertThat(fieldState.text.toString()).isEqualTo("Rid")
            resultsScope.onSearchQueryChange(title)
        }

        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(title)))
        composeRule.onNodeWithText("Results for $title").assertIsDisplayed()
        assertThat(query.value).isEqualTo(title)
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun undoAndRedoUpdateResultsAndTheClearButton() {
        showSearchBar()
        openSearch()
        val field = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
        field.performTextInput("ridge")
        composeRule.onNodeWithText("Results for ridge").assertIsDisplayed()

        composeRule.runOnIdle { fieldState.undoState.undo() }

        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        composeRule.onNodeWithText("Results for ").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()

        composeRule.runOnIdle { fieldState.undoState.redo() }

        field.assertTextContains("ridge")
        composeRule.onNodeWithText("Results for ridge").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertIsDisplayed()
    }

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
        val content = ShellTopSearchContent(
            onSubmit = { submitted = it.currentSearchQuery() },
            results = { searchScope, onSubmit ->
                resultsScope = searchScope
                submitResult = onSubmit
                ResultsProbe(searchScope)
            }
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val typed = rememberHomeSearchQuery(scope) { query.value }
                fieldState = typed.state
                MapTopSearchBar(
                    scope = scope,
                    isSearchActive = isSearchActive.value,
                    currentQuery = { query.value },
                    query = typed,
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
