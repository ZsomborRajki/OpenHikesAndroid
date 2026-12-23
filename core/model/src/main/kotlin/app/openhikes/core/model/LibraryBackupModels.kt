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

    /** A saved hike, named by the outcome, has a damaged route that could not be decoded for backup. */
    UNREADABLE_ROUTE,

    /** The backup file could not be written. A partial file was removed, or is named by the outcome. */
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

/** The file called [name] that an interrupted backup was to be written to, and its [fate]. */
data class InterruptedBackupFile(val name: String, val fate: Fate) {
    enum class Fate {
        /** The file made for the backup was removed: it was cut off, or nothing had been written to it. */
        REMOVED,

        /** The older file the hiker chose to replace is as it was. */
        OLDER_FILE_KEPT,

        /**
         * Not removed, because it could not be, or because it may hold more than this backup's
         * beginning: the hiker's older file, or the whole backup. It may also be gone already.
         */
        MAY_BE_INCOMPLETE
    }
}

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

    /**
     * [hikeTitle] is the hike that stopped the operation, when [reason] is about one hike.
     * [incompleteFile] is the file a backup may have left incomplete ([InterruptedBackupFile.Fate.MAY_BE_INCOMPLETE]).
     */
    data class Failed(
        override val operation: LibraryBackupOperation,
        val reason: LibraryBackupFailure,
        val hikeTitle: String? = null,
        val incompleteFile: String? = null
    ) : LibraryBackupOutcome

    /**
     * The process ended before the operation was done, as a later launch found. [backupFile] is what
     * a backup left; `null` is a restore, whose hikes added so far stay and which can be run again.
     */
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
