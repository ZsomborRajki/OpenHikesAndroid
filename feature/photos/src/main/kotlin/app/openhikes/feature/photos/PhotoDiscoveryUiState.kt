package app.openhikes.feature.photos

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.LibraryPhotoMatch

sealed interface PhotoDiscoveryPhase {
    data object Loading : PhotoDiscoveryPhase

    data object Choose : PhotoDiscoveryPhase

    data object Matching : PhotoDiscoveryPhase

    data object Unsupported : PhotoDiscoveryPhase

    data object ReadFailed : PhotoDiscoveryPhase

    data class Empty(val photoReadFailed: Boolean = false) : PhotoDiscoveryPhase

    data class Results(
        val matches: List<LibraryPhotoMatch>,
        val selectedIds: Set<String>,
        val photoReadFailed: Boolean = false,
        val importFailed: Boolean = false,
        val pickRevision: Long = 0L
    ) : PhotoDiscoveryPhase {
        val selectedCount: Int
            get() = selectedIds.size

        val allSelected: Boolean
            get() = matches.isNotEmpty() && selectedIds.size == matches.size
    }

    data class Importing(val completed: Int, val total: Int) : PhotoDiscoveryPhase
}

@Immutable
data class PhotoDiscoveryUiState(
    val phase: PhotoDiscoveryPhase = PhotoDiscoveryPhase.Loading,
    val shouldClose: Boolean = false
)

sealed interface PhotoDiscoveryAction {
    data class PickedPhotos(val uris: List<String>) : PhotoDiscoveryAction

    data class ToggleSelection(val assetId: String) : PhotoDiscoveryAction

    data object PickerUnavailable : PhotoDiscoveryAction

    data object ToggleSelectAll : PhotoDiscoveryAction

    data object AddSelected : PhotoDiscoveryAction

    data object RetryLoad : PhotoDiscoveryAction
}
