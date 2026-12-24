package app.openhikes.core.testing.android

import app.openhikes.core.data.LibraryBackupRepository
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.model.RetainedLibraryState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * In-memory [LibraryBackupRepository] whose operations stay [LibraryBackupState.Running] until a
 * test calls [finish], so UI tests can observe progress and outcomes deterministically.
 */
class FakeLibraryBackupRepository(private val fileName: String = "OpenHikes Library 2026-12-14.zip") :
    LibraryBackupRepository {
    private val mutableState = MutableStateFlow<LibraryBackupState>(LibraryBackupState.Idle)
    val backupUris = mutableListOf<String>()
    val restoreUris = mutableListOf<String>()

    override val state: StateFlow<LibraryBackupState> = mutableState
    override val recoveryState = MutableStateFlow<LibraryRecoveryState>(LibraryRecoveryState.Idle)
    override val retainedLibrary = MutableStateFlow(RetainedLibraryState())
    val recoveryUris = mutableListOf<String>()
    var retainedLibraryRefreshes = 0
        private set

    override fun startRecovery(uriString: String): Boolean {
        recoveryUris.add(uriString)
        recoveryState.value = LibraryRecoveryState.Restoring
        return true
    }

    override suspend fun refreshRetainedLibrary() {
        retainedLibraryRefreshes++
    }

    override fun deleteRetainedLibrary() {
        retainedLibrary.value = RetainedLibraryState()
    }

    override fun backupFileName(): String = fileName

    override fun startBackup(uriString: String): Boolean = start(LibraryBackupOperation.BACK_UP) {
        backupUris.add(uriString)
    }

    override fun startRestore(uriString: String): Boolean = start(LibraryBackupOperation.RESTORE) {
        restoreUris.add(uriString)
    }

    /** Finds nothing; a test reports an interruption with [finish]. */
    override fun checkUnfinished() = Unit

    override fun dismissOutcome() {
        if (mutableState.value is LibraryBackupState.Finished) {
            mutableState.value = LibraryBackupState.Idle
        }
    }

    fun report(completedHikes: Int, totalHikes: Int) {
        val running = mutableState.value as? LibraryBackupState.Running ?: return
        mutableState.value = running.copy(completedHikes = completedHikes, totalHikes = totalHikes)
    }

    fun finish(outcome: LibraryBackupOutcome) {
        mutableState.value = LibraryBackupState.Finished(outcome)
    }

    private inline fun start(operation: LibraryBackupOperation, record: () -> Unit): Boolean {
        if (mutableState.value is LibraryBackupState.Running) return false
        record()
        mutableState.value = LibraryBackupState.Running(operation)
        return true
    }
}
