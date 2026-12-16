package app.openhikes.core.model

/**
 * Which whole-library transfer a [LibraryBackupState] describes.
 */
enum class LibraryBackupOperation {
    BACK_UP,
    RESTORE
}

/**
 * Why a library backup or restore stopped without finishing.
 */
enum class LibraryBackupFailure {
    /** The picked file is not an OpenHikes library backup (not a zip, or no `library.json`). */
    NOT_A_BACKUP,

    /** The backup was written by a newer archive format version than this app reads. */
    NEWER_VERSION,

    /** The backup or library passes a restore bound (entries, hikes, photos, items, or bytes). */
    TOO_LARGE,

    /** The picked file could not be opened or read to the end. */
    UNREADABLE,

    /** The backup file could not be written; any partial file was removed. */
    WRITE_FAILED,

    /** Restored hikes could not be saved on this phone; hikes saved before the failure stay. */
    SAVE_FAILED
}

/**
 * Finished result of a library backup or restore, kept until the hiker dismisses it.
 */
sealed interface LibraryBackupOutcome {
    val operation: LibraryBackupOperation

    /**
     * [photosLeftOut] counts photos whose originals pass the size a restore accepts, so the backup
     * keeps their records without the files rather than becoming one that cannot be restored.
     */
    data class BackedUp(val hikeCount: Int, val photoCount: Int, val photosLeftOut: Int = 0) : LibraryBackupOutcome {
        override val operation: LibraryBackupOperation
            get() = LibraryBackupOperation.BACK_UP
    }

    /**
     * [alreadyPresentCount] hikes were skipped because a hike with the same id is already in the
     * library; [unreadableCount] hikes were skipped because their record failed validation.
     */
    data class Restored(val restoredHikeCount: Int, val alreadyPresentCount: Int, val unreadableCount: Int) :
        LibraryBackupOutcome {
        override val operation: LibraryBackupOperation
            get() = LibraryBackupOperation.RESTORE
    }

    data class Failed(override val operation: LibraryBackupOperation, val reason: LibraryBackupFailure) :
        LibraryBackupOutcome
}

/**
 * Observable state of the one library backup or restore that may run at a time.
 */
sealed interface LibraryBackupState {
    data object Idle : LibraryBackupState

    /**
     * [totalHikes] is `null` until the operation knows how many hikes it covers.
     */
    data class Running(
        val operation: LibraryBackupOperation,
        val completedHikes: Int = 0,
        val totalHikes: Int? = null
    ) : LibraryBackupState {
        val fraction: Float?
            get() = totalHikes?.takeIf { it > 0 }?.let { total ->
                (completedHikes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            }
    }

    data class Finished(val outcome: LibraryBackupOutcome) : LibraryBackupState
}
