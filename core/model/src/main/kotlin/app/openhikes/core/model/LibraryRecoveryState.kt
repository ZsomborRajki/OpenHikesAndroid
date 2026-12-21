package app.openhikes.core.model

/** The launch notice's explicit recovery from a verified library backup. */
sealed interface LibraryRecoveryState {
    data object Idle : LibraryRecoveryState
    data object Restoring : LibraryRecoveryState
    data class Failed(val reason: LibraryBackupFailure) : LibraryRecoveryState
    data class Ready(val restored: LibraryBackupOutcome.Restored) : LibraryRecoveryState
}

/** Kept originals from a previous recovery, removable only on the hiker's request. */
data class RetainedLibraryState(
    val hasFiles: Boolean = false,
    val isDeleting: Boolean = false,
    val deleteFailed: Boolean = false
)
