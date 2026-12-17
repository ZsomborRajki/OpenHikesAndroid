package app.openhikes.feature.photos

import androidx.compose.runtime.Immutable
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoUnavailableReason

/**
 * Captured hike and photo identity for an open photo-deletion confirmation dialog.
 */
@Immutable
data class PendingPhotoDeletion(val hikeId: HikeId, val photoId: String)

/**
 * Load status for a single page inside [HikePhotoViewerScreen].
 */
sealed interface PhotoPageContent {
    data object Loading : PhotoPageContent

    data class Ready(val bytes: ByteArray) : PhotoPageContent {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Ready && bytes.contentEquals(other.bytes))

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    data class Unavailable(val reason: PhotoUnavailableReason) : PhotoPageContent
}

/**
 * Immutable UI state for the full-screen swipeable photograph viewer.
 */
@Immutable
data class HikePhotoViewerUiState(
    val hikeTitle: String = "",
    val photos: List<HikePhoto> = emptyList(),
    val currentPhotoId: String? = null,
    val isMapRevealed: Boolean = false,
    val shareablePhotoIds: Set<String> = emptySet(),
    val pendingDelete: PendingPhotoDeletion? = null,
    val isDeleting: Boolean = false,
    val pendingRevealMapToken: Long = 0L,
    val pendingExpandFullHeightToken: Long = 0L,
    val pendingSharePhoto: PreparedSharePhoto? = null,
    val errorMessage: PhotoViewerError? = null,
    val shouldClose: Boolean = false,
    /** Commons copies whose missing picture is being downloaded again. */
    val downloadingPhotoIds: Set<String> = emptySet(),
    /** Commons copies Commons answered it can no longer give, this visit. */
    val goneFromCommonsPhotoIds: Set<String> = emptySet(),
    /** Bumped for a photo whose page must load again, after its picture was downloaded. */
    val pageReloadKeys: Map<String, Int> = emptyMap()
) {
    val showDeleteDialog: Boolean
        get() = pendingDelete != null

    val currentIndex: Int
        get() = currentPhotoId?.let { id -> photos.indexOfFirst { it.id == id } }
            ?.takeIf { it >= 0 }
            ?: if (photos.isNotEmpty()) 0 else -1

    val currentPhoto: HikePhoto?
        get() = currentIndex.takeIf { it in photos.indices }?.let { photos[it] }

    val canStepPrevious: Boolean
        get() = currentIndex > 0

    val canStepNext: Boolean
        get() = currentIndex in 0 until photos.lastIndex

    val canShareCurrent: Boolean
        get() = currentPhoto?.id?.let { it in shareablePhotoIds } == true
}

enum class PhotoViewerError {
    SHARE_FAILED,
    DELETE_FAILED,
    DOWNLOAD_OFFLINE,
    DOWNLOAD_DATA_SAVER,
    DOWNLOAD_FAILED
}

sealed interface HikePhotoViewerAction {
    data class SelectPhoto(val photoId: String) : HikePhotoViewerAction

    data object StepPrevious : HikePhotoViewerAction

    data object StepNext : HikePhotoViewerAction

    data object ShowOnMap : HikePhotoViewerAction

    data object TapPhotoSurface : HikePhotoViewerAction

    data object ShareCurrent : HikePhotoViewerAction

    data object RequestDelete : HikePhotoViewerAction

    data class RequestDeletePhoto(val photoId: String) : HikePhotoViewerAction

    data object ConfirmDelete : HikePhotoViewerAction

    data class ConfirmDeleteTarget(val target: PendingPhotoDeletion) : HikePhotoViewerAction

    data object DismissDelete : HikePhotoViewerAction

    data object DismissError : HikePhotoViewerAction

    data object ConsumeRevealMap : HikePhotoViewerAction

    data object ConsumeExpandFullHeight : HikePhotoViewerAction

    data object ConsumeShareFile : HikePhotoViewerAction

    /** The prepared copy could not be handed to the share sheet. */
    data object ShareSheetFailed : HikePhotoViewerAction

    /** Try Again on a Commons copy whose picture is not on this device. */
    data class RetryDownload(val photoId: String) : HikePhotoViewerAction
}
