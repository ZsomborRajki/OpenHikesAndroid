package app.openhikes.shell

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.ui.components.rememberHikeLineLookup
import app.openhikes.feature.map.MapSearchResultsPane

/**
 * Production [ShellTopSearchContent]: lists unified search results from [searchViewModel] inside
 * the top search bar's full-screen search, and forwards open/close, submit and clear to it.
 *
 * Search failures surface through `HomeSheetHost`, which stays composed underneath and shares the
 * same ViewModel, so the error dialog is not shown twice.
 */
@Composable
internal fun rememberHomeTopSearchContent(searchViewModel: HomeSearchViewModel): ShellTopSearchContent =
    remember(searchViewModel) {
        ShellTopSearchContent(
            onExpandedChange = { expanded, scope ->
                searchViewModel.onSearchFocusChanged(
                    focused = expanded,
                    currentQuery = scope.searchQueryState.value,
                    isTakenOver = scope.isSearchActiveState.value
                )
            },
            onSubmit = { scope -> searchViewModel.submitCurrentQuery(scope) },
            onClear = { scope -> searchViewModel.clearSearch(scope) },
            results = { scope -> HomeTopSearchResults(searchViewModel = searchViewModel, scope = scope) }
        )
    }

@Composable
private fun ColumnScope.HomeTopSearchResults(searchViewModel: HomeSearchViewModel, scope: ShellHomeScope) {
    val uiState by searchViewModel.uiState.collectAsStateWithLifecycle()
    MapSearchResultsPane(
        uiState = uiState,
        lines = rememberHikeLineLookup(searchViewModel.rowLines.collectAsStateWithLifecycle()),
        communityLines = rememberHikeLineLookup(searchViewModel.communityRowLines.collectAsStateWithLifecycle()),
        onSelectHike = { searchViewModel.selectHike(it, scope) },
        onSelectCommunityListing = { searchViewModel.selectCommunityListing(it, scope) },
        onSelectPlace = { searchViewModel.selectPlace(it, scope) },
        onSubmitQuery = { searchViewModel.submitCurrentQuery(scope) },
        modifier = Modifier.weight(1f)
    )
}
