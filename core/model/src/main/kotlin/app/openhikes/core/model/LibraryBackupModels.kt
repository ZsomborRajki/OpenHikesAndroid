package app.openhikes.core.model

import kotlinx.serialization.Serializable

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

    /** Staging the backup would leave less than the phone's free space reserve. */
    INSUFFICIENT_SPACE,

    /** The picked file could not be opened or read to the end. */
    UNREADABLE,

    /** A saved hike, named by the outcome, has a damaged route that could not be decoded for backup. */
    UNREADABLE_ROUTE,

    /**
     * The backup file could not be written or stored. Any partial file was removed, unless its provider
     * had stopped answering.
     */
    WRITE_FAILED,

    /** Restored hikes could not be saved on this phone; hikes saved before the failure stay. */
    SAVE_FAILED,

    /**
     * The library could not be opened this launch and runs on temporary storage, so nothing was
     * read or written: a backup of the stand-in could replace a real one, and a restore would
     * write photos at the paths of the kept library's own.
     */
    LIBRARY_UNAVAILABLE
}

/**
 * The file called [name], or `null` when its provider did not say, that an interrupted backup was to
 * be written to. It may hold any part of the backup, or all of it, unless it [isUntouchedOlderFile]:
 * one the hiker chose to replace, which had not been opened. Nobody has looked since whether it is
 * still there.
 */
@Serializable
data class InterruptedBackupFile(val name: String?, val isUntouchedOlderFile: Boolean = false)

/**
 * Finished result of a library backup or restore, kept until the hiker dismisses it.
 */
sealed interface LibraryBackupOutcome {
    val operation: LibraryBackupOperation

    /**
     * [oversizedPhotoCount] counts originals past the restore size cap, and [unavailablePhotoCount]
     * counts expected originals that were missing or unreadable on this phone; both keep their
     * metadata without files.
     */
    data class BackedUp(
        val hikeCount: Int,
        val photoCount: Int,
        val oversizedPhotoCount: Int = 0,
        val unavailablePhotoCount: Int = 0
    ) : LibraryBackupOutcome {
        override val operation: LibraryBackupOperation
            get() = LibraryBackupOperation.BACK_UP

        val photosLeftOut: Int
            get() = oversizedPhotoCount + unavailablePhotoCount
    }

    /**
     * [alreadyPresentCount] hikes were skipped because a hike with the same id is already in the
     * library; [unreadableCount] hikes were skipped because their record failed validation.
     * [missingPhotoCount] and [invalidPhotoCount] count expected originals in restored hikes whose
     * files were absent or not valid images; their metadata was still restored.
     */
    data class Restored(
        val restoredHikeCount: Int,
        val alreadyPresentCount: Int,
        val unreadableCount: Int,
        val missingPhotoCount: Int = 0,
        val invalidPhotoCount: Int = 0
    ) : LibraryBackupOutcome {
        override val operation: LibraryBackupOperation
            get() = LibraryBackupOperation.RESTORE

        val missingOrInvalidPhotoCount: Int
            get() = missingPhotoCount + invalidPhotoCount
    }

    /** [hikeTitle] is the hike that stopped the operation, when [reason] is about one hike. */
    data class Failed(
        override val operation: LibraryBackupOperation,
        val reason: LibraryBackupFailure,
        val hikeTitle: String? = null
    ) : LibraryBackupOutcome

    /**
     * The process ended before the operation was done. Written to disk while it runs, for a later
     * launch to say. `null` for [backupFile] is a restore, whose hikes added so far stay and which can
     * be run again.
     */
    @Serializable
    data class Interrupted(val backupFile: InterruptedBackupFile?) : LibraryBackupOutcome {
        override val operation: LibraryBackupOperation
            get() = if (backupFile == null) LibraryBackupOperation.RESTORE else LibraryBackupOperation.BACK_UP
    }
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
