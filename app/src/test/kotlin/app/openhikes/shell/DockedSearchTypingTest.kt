package app.openhikes.shell

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The side panel's search, the one My Hikes is searched with there. The query comes back through the
 * home state, and typing is faster than that.
 */
@RunWith(RobolectricTestRunner::class)
class DockedSearchTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    /** What the shell's view model holds. */
    private val query = MutableStateFlow("")
    private var submitted: String? = null
    private lateinit var fieldState: TextFieldState

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun submittingImmediatelyAfterUndoAndRedoUsesTheVisibleText() {
        showSearch()
        searchField().performTextInput("ridge")
        val submit = searchField().fetchSemanticsNode().config[SemanticsActions.OnImeAction]

        composeRule.runOnIdle {
            fieldState.undoState.undo()
            submit.action?.invoke()
            assertThat(submitted).isEmpty()
        }
        composeRule.runOnIdle {
            fieldState.undoState.redo()
            submit.action?.invoke()
            assertThat(submitted).isEqualTo("ridge")
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun aNewerOwnerChangeWinsOverUndoAtSubmission() {
        showSearch()
        searchField().performTextInput("ridge")
        val submit = searchField().fetchSemanticsNode().config[SemanticsActions.OnImeAction]

        composeRule.runOnIdle {
            fieldState.undoState.undo()
            query.value = "Lake"
            submit.action?.invoke()
            assertThat(submitted).isEqualTo("Lake")
        }
        assertSearchShows("Lake")
    }

    @Test
    fun aSearchTypedFasterThanTheQueryComesBackKeepsEveryLetter() {
        val copy = mutableStateOf("")
        showSearch { copy }

        "thumsee".forEachIndexed { index, letter ->
            searchField().performTextInput(letter.toString())
            copy.value = "thumsee".take(index)
            composeRule.waitForIdle()
        }

        assertSearchShows("thumsee")
        searchField().performImeAction()
        assertThat(submitted).isEqualTo("thumsee")
    }

    @Test
    fun leavingTheSearchClearsIt() {
        showSearch()
        searchField().performTextInput("thumsee")

        composeRule.runOnIdle { query.value = "" }

        assertSearchShows("")
    }

    @Test
    fun aChosenPlaceLeavesItsNameInTheField() {
        showSearch()
        searchField().performTextInput("konig")

        composeRule.runOnIdle { query.value = "Königssee" }

        assertSearchShows("Königssee")
        searchField().performTextInput("!")
        assertThat(query.value).isEqualTo("Königssee!")
    }

    @Test
    fun theClearButtonEmptiesTheFieldAtOnce() {
        showSearch()
        searchField().performTextInput("thumsee")

        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).performClick()

        assertSearchShows("")
        assertThat(query.value).isEmpty()
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
    }

    /** [queryState] is the copy of the query the home screen reads, collected as the shell collects it. */
    private fun showSearch(queryState: @Composable () -> State<String> = { query.collectAsStateWithLifecycle() }) {
        val focusRequester = FocusRequester()
        composeRule.setContent {
            val scope = ShellHomeScope(
                searchQueryState = queryState(),
                isSearchActiveState = remember { mutableStateOf(true) },
                isSheetCoveringMapState = remember { mutableStateOf(false) },
                onSearchQueryChange = { query.value = it },
                onClearSearch = { query.value = "" },
                onSearchFocusChanged = {},
                onOpenSettings = {},
                onOpenHike = {},
                onHikeDeleted = {},
                currentSearchQuery = { query.value }
            )
            OpenHikesTheme(dynamicColor = false) {
                val typed = rememberHomeSearchQuery(scope)
                fieldState = typed.state
                HomeDockedHeader(
                    typed = typed,
                    scope = scope,
                    showChips = false,
                    tipsStateFlow = MutableStateFlow(FirstRunTipsState()),
                    onDismissTip = {},
                    onClearSearch = scope.onClearSearch,
                    onSubmitSearch = { submitted = query.value },
                    onSearchFocusChanged = {},
                    searchFocusRequester = focusRequester
                )
            }
        }
    }

    private fun searchField() = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)

    private fun assertSearchShows(text: String) {
        searchField().assert(
            SemanticsMatcher("holds \"$text\"") { node ->
                node.config.getOrNull(SemanticsProperties.EditableText)?.text == text
            }
        )
    }
}
