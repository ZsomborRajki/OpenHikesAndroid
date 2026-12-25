package app.openhikes

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.feature.hikes.HikeLibraryScreen
import app.openhikes.feature.hikes.HikeLibraryUiState
import app.openhikes.shell.HomeDockedHeader
import app.openhikes.shell.ShellHomeScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * My Hikes with nothing saved, as the shell's home screen lays it out: under the docked search field
 * and the home chips in the side panel, and alone in the compact sheet, where both float over the map.
 */
@Composable
internal fun PreviewHomeContent(scope: ShellHomeScope) {
    Column {
        if (scope.showsInlineSearch) {
            HomeDockedHeader(
                scope = scope,
                showChips = true,
                tipsStateFlow = remember { MutableStateFlow(FirstRunTipsState.Disabled) },
                onDismissTip = {},
                onClearSearch = scope.onClearSearch,
                onSubmitSearch = {},
                onSearchFocusChanged = scope.onSearchFocusChanged,
                searchFocusRequester = remember { FocusRequester() }
            )
        }
        HikeLibraryScreen(
            uiState = HikeLibraryUiState(),
            onOpenHike = scope.onOpenHike,
            onRequestDelete = {},
            onConfirmDelete = {},
            onCancelDelete = {}
        )
    }
}
