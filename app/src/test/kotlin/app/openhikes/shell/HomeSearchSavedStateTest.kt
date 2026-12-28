package app.openhikes.shell

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
class HomeSearchSavedStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val recreation = StateRestorationTester(composeRule)
    private lateinit var registry: SaveableStateRegistry
    private val query = mutableStateOf("")

    @Test
    fun fullScreenSearchLeavesALargePasteToTheShell() {
        openSearch(docked = false)
        checkLargePaste()
    }

    @Test
    fun fullScreenSearchDropsLongUndoHistory() {
        openSearch(docked = false)
        checkLongHistory()
    }

    @Test
    fun sidePanelSearchLeavesALargePasteToTheShell() {
        openSearch(docked = true)
        checkLargePaste()
    }

    @Test
    fun sidePanelSearchDropsLongUndoHistory() {
        openSearch(docked = true)
        checkLongHistory()
    }

    @Test
    fun ordinarySearchReopensWithItsSelection() {
        openSearch(docked = false)
        field().performTextInput("Lake Louise")
        field().performTextInputSelection(TextRange(5, 11))

        recreation.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertIsDisplayed()
        field().assertTextContains("Lake Louise")
        field().assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(5, 11)))
    }

    private fun checkLargePaste() {
        val paste = "Ridge ".repeat(6_000)
        field().performTextInput(paste)
        field().assertTextContains(paste)
        assertThat(query.value).isEqualTo(paste)

        checkSavedSize()
        recreation.emulateSavedInstanceStateRestore()

        field().assertTextContains(paste)
    }

    private fun checkLongHistory() {
        repeat(12) { index -> field().performTextReplacement(('a' + index).toString().repeat(2_000)) }
        field().performTextReplacement("Lake")
        field().performTextInputSelection(TextRange(2))

        checkSavedSize()
        recreation.emulateSavedInstanceStateRestore()

        field().assertTextContains("Lake")
        field().assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(2)))
    }

    // Include every saveable provider in the bar, with room for registry and Material metadata.
    private fun checkSavedSize() {
        val characters = composeRule.runOnIdle { registry.performSave().values.toString().length }
        assertThat(characters).isLessThan(20_000)
    }

    private fun field() = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)

    private fun openSearch(docked: Boolean) {
        val active = mutableStateOf(false)
        val scope = ShellHomeScope(
            searchQueryState = query,
            isSearchActiveState = active,
            isSheetCoveringMapState = mutableStateOf(false),
            onSearchQueryChange = { query.value = it },
            onClearSearch = { query.value = "" },
            onSearchFocusChanged = {},
            showsInlineSearch = docked,
            onTopSearchExpandedChange = { active.value = it },
            onOpenSettings = {},
            onOpenHike = {},
            onHikeDeleted = {}
        )
        recreation.setContent {
            registry = requireNotNull(LocalSaveableStateRegistry.current)
            OpenHikesTheme(dynamicColor = false) {
                if (docked) {
                    HomeDockedHeader(
                        scope = scope,
                        showChips = false,
                        tipsStateFlow = remember { MutableStateFlow(FirstRunTipsState.Disabled) },
                        onDismissTip = {},
                        onClearSearch = scope.onClearSearch,
                        onSubmitSearch = {},
                        onSearchFocusChanged = {},
                        searchFocusRequester = remember { FocusRequester() }
                    )
                } else {
                    MapTopSearchBar(
                        scope = scope,
                        isSearchActive = active.value,
                        currentQuery = scope.currentSearchQuery,
                        content = ShellTopSearchContent(),
                        isCoveredByRoute = { false }
                    )
                }
            }
        }
        field().performClick()
        if (!docked) composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertIsDisplayed()
    }
}
