package app.openhikes.shell

import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.viewmodel.ViewModelStoreProvider
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.ui.navigation.PARENT_VIEW_MODEL_STORE

/**
 * Subpages keep their own saved UI state and transitions. Where a parent owns work across pages
 * (a Settings write or a cache clear), its entry alone determines when that work is cleared.
 */
internal fun parentViewModelStoreDecorator(stores: ViewModelStoreProvider) = NavEntryDecorator<NavKey> { entry ->
    val parentKey = entry.metadata[PARENT_VIEW_MODEL_STORE]
    if (parentKey == null) {
        entry.Content()
    } else {
        val owner = rememberViewModelStoreOwner(parentKey, stores)
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { entry.Content() }
    }
}
