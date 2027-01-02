package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.common.photos.HikeArchivePhotosUnavailableException
import app.openhikes.core.common.photos.HikeArchiveTooLargeException
import app.openhikes.core.data.HikeExportReadException
import app.openhikes.core.data.HikeExportSnapshotExpiredException
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PreparedShareFile
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch

/** What [HikeDetailUiState] shows of sharing and saving the hike. */
internal data class HikeDetailShareState(
    val archivePhotosPrompt: HikeArchivePhotosPrompt?,
    val gpxLimitPrompt: HikeGpxLimitPrompt?,
    val exportSuccess: Boolean,
    val isPreparingDocument: Boolean,
    val share: HikeShareState
)

/**
 * Shares one hike or saves it to Files, as GPX or as the archive with photographs: one file at a
 * time, with what has to be asked on the way.
 *
 * Files are prepared in [scope] and end with the screen. Writing a saved document and discarding a
 * prepared file run in [applicationScope], so closing the screen doesn't cut them short. A save
 * waiting for Files is kept in the saved state ([HikeSaveRequests]).
 */
internal class HikeDetailShare(
    private val hikeId: HikeId,
    private val hikeRepository: HikeRepository,
    savedState: SavedStateHandle,
    private val scope: CoroutineScope,
    private val applicationScope: CoroutineScope,
    private val showError: (HikeDetailError) -> Unit,
    private val clearError: () -> Unit
) {
    private val saveRequests = HikeSaveRequests(hikeId, savedState)
    val saveRequest = saveRequests.request
    private var saveWrite: Job? = null
    private val archivePhotosPromptState = MutableStateFlow<HikeArchivePhotosPrompt?>(null)
    private val pendingOversizedGpx = MutableStateFlow<PendingOversizedGpx?>(null)
    private val exportSuccessState = MutableStateFlow(false)
    private val isPreparingDocumentState = MutableStateFlow(false)
    private val shareState = MutableStateFlow(HikeShareState())
    private var archiveSavePlan: ArchiveSavePlan? = null

    val state: Flow<HikeDetailShareState> = combine(
        archivePhotosPromptState,
        pendingOversizedGpx,
        exportSuccessState,
        isPreparingDocumentState,
        shareState
    ) { archivePrompt, oversizedGpx, success, preparingDocument, share ->
        HikeDetailShareState(
            archivePhotosPrompt = archivePrompt,
            gpxLimitPrompt = oversizedGpx?.target,
            exportSuccess = success,
            isPreparingDocument = preparingDocument,
            share = share
        )
    }

    /** *Share* or *Save to Files*, for the GPX file or the archive with photographs. */
    fun onShareAction(action: HikeShareAction) {
        when (action) {
            is HikeShareAction.Share -> requestShare(action.format)
            is HikeShareAction.SaveToFiles -> when (action.format) {
                HikeExportFormat.GPX -> requestExportGpx()
                HikeExportFormat.PHOTO_ARCHIVE -> requestExportArchive()
            }
        }
    }

    /**
     * Writes the file for Android's share sheet off the main thread. A second request while one
     * is still being written or waiting for the sheet is dropped, so a double tap shares once.
     */
    private fun requestShare(format: HikeExportFormat, allowedMissingPhotoIds: Set<String> = emptySet()) {
        if (!canPrepareExport()) return
        clearError()
        exportSuccessState.value = false
        shareState.value = HikeShareState(preparing = format)
        scope.launch {
            val result = hikeRepository.prepareShareFile(
                hikeId = hikeId,
                format = format,
                allowedMissingPhotoIds = allowedMissingPhotoIds
            )
            val prepared = result.getOrNull()
            if (prepared?.exceedsGpxImportLimits == true) {
                pendingOversizedGpx.value = PendingOversizedGpx.Share(prepared)
                shareState.value = HikeShareState()
                return@launch
            }
            shareState.value = HikeShareState(ready = prepared)
            if (prepared == null) {
                val error = result.exceptionOrNull()
                if (error is HikeArchivePhotosUnavailableException) {
                    archivePhotosPromptState.value = HikeArchivePhotosPrompt(
                        target = HikeArchiveExportTarget.SHARE,
                        availability = error.availability
                    )
                } else {
                    showError(
                        when (error) {
                            is HikeExportReadException -> HikeDetailError.EXPORT_UNREADABLE
                            is HikeArchiveTooLargeException -> HikeDetailError.ARCHIVE_TOO_LARGE
                            else -> HikeDetailError.SHARE_FAILED
                        }
                    )
                }
            }
        }
    }

    /**
     * The route has handed the prepared file to the share sheet, or [opened] is false because the
     * sheet couldn't be opened for it.
     */
    fun onShareSheetOpened(opened: Boolean) {
        shareState.value = HikeShareState()
        if (!opened) {
            showError(HikeDetailError.SHARE_FAILED)
        }
    }

    private fun canPrepareExport(): Boolean = !isPreparingDocumentState.value &&
        !shareState.value.isBusy &&
        saveRequest.value == null &&
        archivePhotosPromptState.value == null &&
        pendingOversizedGpx.value == null &&
        saveWrite?.isActive != true

    private fun prepareDocument(prepare: suspend (String) -> Unit) {
        if (!canPrepareExport()) return
        clearError()
        exportSuccessState.value = false
        isPreparingDocumentState.value = true
        scope.launch {
            val requestId = UUID.randomUUID().toString()
            try {
                prepare(requestId)
            } finally {
                isPreparingDocumentState.value = false
            }
        }
    }

    private fun requestExportGpx() = prepareDocument { requestId ->
        hikeRepository.prepareGpxSave(hikeId, requestId).onSuccess { prepared ->
            val request = HikeSaveRequest(requestId, HikeExportFormat.GPX, prepared.fileName)
            if (prepared.exceedsImportLimits) {
                pendingOversizedGpx.value = PendingOversizedGpx.Save(request)
            } else {
                saveRequests.prepare(request)
            }
        }.onFailure(::showDocumentSaveFailure)
    }

    private fun requestExportArchive(allowedMissingPhotoIds: Set<String> = emptySet()) = prepareDocument { requestId ->
        hikeRepository.prepareHikeArchiveFileName(hikeId, allowedMissingPhotoIds).onSuccess { plan ->
            archiveSavePlan = ArchiveSavePlan(allowedMissingPhotoIds, plan.photoIds)
            saveRequests.prepare(HikeSaveRequest(requestId, HikeExportFormat.PHOTO_ARCHIVE, plan.fileName))
        }.onFailure(::showDocumentSaveFailure)
    }

    fun onGpxLimitPromptChoice(confirmed: Boolean) {
        val pending = pendingOversizedGpx.getAndUpdate { null } ?: return
        if (confirmed) {
            when (pending) {
                is PendingOversizedGpx.Save -> saveRequests.prepare(pending.request)
                is PendingOversizedGpx.Share -> shareState.value = HikeShareState(ready = pending.file)
            }
        } else {
            applicationScope.launch {
                when (pending) {
                    is PendingOversizedGpx.Save -> hikeRepository.discardPreparedGpxSave(pending.request.id)
                    is PendingOversizedGpx.Share -> hikeRepository.discardPreparedHikeShare(pending.file)
                }
            }
        }
    }

    fun claimSaveDocumentLaunch(requestId: String): Boolean = saveRequests.claimLaunch(requestId)

    fun onSaveDocumentLaunchFailed(requestId: String) {
        onSaveDocumentResult(requestId, null)
        showError(HikeDetailError.EXPORT_FAILED)
    }

    fun onSaveDocumentResult(requestId: String, uriString: String?) {
        val request = saveRequests.consumeResult(requestId) ?: return
        val archive = archiveSavePlan
        archiveSavePlan = null
        saveWrite = applicationScope.launch {
            val result = when {
                uriString == null -> {
                    if (request.format == HikeExportFormat.GPX) hikeRepository.discardPreparedGpxSave(requestId)
                    return@launch
                }

                request.format == HikeExportFormat.GPX -> hikeRepository.writePreparedGpxSave(requestId, uriString)

                archive == null -> {
                    hikeRepository.deleteEmptyExportDocument(uriString)
                    Result.failure(HikeExportSnapshotExpiredException())
                }

                else -> hikeRepository.exportHikeArchiveToUri(
                    hikeId = hikeId,
                    uriString = uriString,
                    allowedMissingPhotoIds = archive.allowedMissingPhotoIds,
                    requiredPhotoIds = archive.requiredPhotoIds
                )
            }
            result.onSuccess { exportSuccessState.value = true }.onFailure(::showDocumentSaveFailure)
        }
    }

    private fun showDocumentSaveFailure(error: Throwable) {
        if (error is HikeArchivePhotosUnavailableException) {
            archivePhotosPromptState.value = HikeArchivePhotosPrompt(
                target = HikeArchiveExportTarget.SAVE_TO_FILES,
                availability = error.availability
            )
        } else {
            showError(
                when (error) {
                    is HikeExportReadException -> HikeDetailError.EXPORT_UNREADABLE
                    is HikeExportSnapshotExpiredException -> HikeDetailError.EXPORT_EXPIRED
                    is HikeArchiveTooLargeException -> HikeDetailError.ARCHIVE_TOO_LARGE
                    else -> HikeDetailError.EXPORT_FAILED
                }
            )
        }
    }

    fun onArchivePromptAction(action: HikeArchivePromptAction) {
        val prompt = archivePhotosPromptState.value ?: return
        archivePhotosPromptState.value = null
        if (action == HikeArchivePromptAction.Dismiss) return
        if (prompt.isPartial) {
            when (prompt.target) {
                HikeArchiveExportTarget.SAVE_TO_FILES ->
                    requestExportArchive(allowedMissingPhotoIds = prompt.availability.missingPhotoIds)
                HikeArchiveExportTarget.SHARE ->
                    requestShare(
                        format = HikeExportFormat.PHOTO_ARCHIVE,
                        allowedMissingPhotoIds = prompt.availability.missingPhotoIds
                    )
            }
        } else {
            when (prompt.target) {
                HikeArchiveExportTarget.SAVE_TO_FILES -> requestExportGpx()
                HikeArchiveExportTarget.SHARE -> requestShare(HikeExportFormat.GPX)
            }
        }
    }

    fun dismissSuccess() {
        exportSuccessState.value = false
    }

    private sealed interface PendingOversizedGpx {
        val target: HikeGpxLimitPrompt

        data class Save(val request: HikeSaveRequest) : PendingOversizedGpx {
            override val target: HikeGpxLimitPrompt get() = HikeGpxLimitPrompt.SAVE
        }

        data class Share(val file: PreparedShareFile) : PendingOversizedGpx {
            override val target: HikeGpxLimitPrompt get() = HikeGpxLimitPrompt.SHARE
        }
    }

    // Revalidate the originals the hiker agreed to carry once Files returns, even if a photo row
    // vanished. A fresh process won't have that consent and refuses the ZIP with a retry message.
    private data class ArchiveSavePlan(val allowedMissingPhotoIds: Set<String>, val requiredPhotoIds: Set<String>)
}
