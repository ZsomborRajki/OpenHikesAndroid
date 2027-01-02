package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.OfflineConnectionRetry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.OfflineConnectionException
import app.openhikes.core.network.OfflineCountryServer
import app.openhikes.core.network.OfflineFileTransferStatus
import app.openhikes.core.network.TileNetworkPolicy
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Executes resumable, policy-aware file transfers and SHA-256 verification for a single queued
 * offline country download, delegating atomic disk installation back to the repository lock. Verified
 * files are synced before that lock is taken: a large map can take seconds, and every tap on the list
 * waits for the lock.
 *
 * A connection error or a `5xx` answer never waits here: the run ends with the try it plans
 * ([OfflineConnectionRetry]) on the download, and WorkManager starts the next run once the wait is
 * over and unmetered Wi-Fi is there. A run that comes sooner, because the process died before
 * WorkManager heard how the last one ended, hands over to that try. Every run asks the network policy
 * before it transfers anything.
 *
 * A full phone is never tried again by itself, and what came down stays for the hiker's Try Again.
 * Every run asks whether the rest still fits before it transfers anything, so that a download does not
 * take the last of a phone that has filled up since it started, which a recording may need. Where the
 * phone fills up during a run, the write that finds no room says so ([isOutOfStorage]).
 *
 * WorkManager can stop a run at any moment, often before this class has seen the lost Wi-Fi behind it.
 * The download then waits for the next run, and says so. Once every file is down it needs no network
 * and no worker: the check and the install go on without the run ([Callbacks.finishStaged]).
 */
@Singleton
@Suppress("TooManyFunctions") // One per step of a run, and one per way it can end.
internal class OfflineCountryDownloadExecutor @Inject constructor(
    private val store: OfflineCountryStore,
    private val server: OfflineCountryServer,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    internal var maxAttemptBytes: Long = DEFAULT_MAX_ATTEMPT_BYTES
    internal var maxAttemptDurationMillis: Long = DEFAULT_MAX_ATTEMPT_DURATION_MILLIS
    internal var verifyFile: suspend (OfflineCountryFile, File) -> Boolean = { file, staged ->
        OfflineCountryDigest.isWhole(file, staged)
    }

    internal sealed interface PendingTransitionResult {
        data class Committed(val download: OfflineCountryDownload) : PendingTransitionResult
        data object Cancelled : PendingTransitionResult
        data object FailedPersistence : PendingTransitionResult
    }

    internal interface Callbacks {
        fun currentDownload(countryId: String): OfflineCountryDownload?
        fun updateDownload(
            countryId: String,
            attemptId: Long,
            transform: (OfflineCountryDownload) -> OfflineCountryDownload
        )

        /** Records a terminal failure for [attemptId] in `pending.json` before showing it. */
        suspend fun failDownload(
            countryId: String,
            attemptId: Long,
            failure: OfflineDownloadFailure,
            writtenBytes: Long? = null,
            stagedRoles: Set<OfflineFileRole>? = null
        ): Boolean

        /**
         * Serializes `pending.json` phase transitions against repository mutations. The download
         * keeps the tries it has had unless [connectionRetry] names the next one.
         */
        suspend fun commitPendingPhase(
            countryId: String,
            attemptId: Long,
            targetPhase: OfflineDownloadPhase,
            writtenBytes: Long? = null,
            stagedRoles: Set<OfflineFileRole>? = null,
            connectionRetry: OfflineConnectionRetry? = null
        ): PendingTransitionResult

        /**
         * Has [verifyAndInstall] carried out for [download], whose files are all staged, whatever becomes
         * of the caller: one that is canceled only stops waiting.
         */
        suspend fun finishStaged(countryId: String, download: OfflineCountryDownload): OfflineDownloadExecutionResult

        suspend fun failVerification(
            countryId: String,
            download: OfflineCountryDownload,
            rejectedFiles: List<OfflineCountryFile>,
            failure: OfflineDownloadFailure
        ): OfflineDownloadExecutionResult
        suspend fun installAndCommit(
            countryId: String,
            download: OfflineCountryDownload,
            files: List<OfflineCountryFile>,
            installedAtEpochMillis: Long
        ): OfflineDownloadExecutionResult
    }

    suspend fun execute(countryId: String, callbacks: Callbacks): OfflineDownloadExecutionResult =
        executeStep(countryId, callbacks).result

    /** One run, as [OfflineCountryRepository.runScheduledDownloadStep] describes it. */
    suspend fun executeStep(
        countryId: String,
        callbacks: Callbacks,
        waitedForTryAt: Long? = null
    ): OfflineDownloadExecutionStep {
        val download = callbacks.currentDownload(countryId)
            ?: return OfflineDownloadExecutionStep(OfflineDownloadExecutionResult.CANCELLED, attemptId = null)
        val planned = download.connectionRetry
        val waitsForTry = planned?.tryAtEpochMillis != waitedForTryAt &&
            (planned?.remainingMillis(clock.nowEpochMillis()) ?: 0L) > 0L
        val result = when {
            download.isStopped -> OfflineDownloadExecutionResult.FAILED
            waitsForTry -> callbacks.commitPendingPhase(
                countryId = countryId,
                attemptId = download.attemptId,
                targetPhase = OfflineDownloadPhase.RETRYING
            ).asResult(committed = OfflineDownloadExecutionResult.RETRY_CONNECTION)

            else -> try {
                resumeDownload(countryId, download, callbacks)
            } catch (stop: CancellationException) {
                recordStop(countryId, download.attemptId, callbacks)
                throw stop
            }
        }
        val retry = callbacks.currentDownload(countryId)
            ?.takeIf { result == OfflineDownloadExecutionResult.RETRY_CONNECTION && it.attemptId == download.attemptId }
            ?.connectionRetry
        return OfflineDownloadExecutionStep(
            result = result,
            attemptId = download.attemptId,
            delayMillis = retry?.remainingMillis(clock.nowEpochMillis()) ?: 0L,
            tryAtEpochMillis = retry?.tryAtEpochMillis
        )
    }

    /**
     * Leaves [attemptId] as it stands once its run was stopped. A pause the run recorded itself stays,
     * and so does a check, which goes on without it.
     */
    private suspend fun recordStop(countryId: String, attemptId: Long, callbacks: Callbacks) {
        val stopped = callbacks.currentDownload(countryId)
            ?.takeIf { it.attemptId == attemptId && it.phase == OfflineDownloadPhase.DOWNLOADING }
            ?: return
        val onDisk = initializeTransferProgress(attemptId, stopped.files)
        if (onDisk.stagedRoles.size == stopped.files.size) {
            callbacks.finishStaged(countryId, stopped)
            return
        }
        withContext(NonCancellable) {
            val writtenBytes = onDisk.bytesByRole.values.sum()
            val stagedRoles = onDisk.stagedRoles.toSet()
            // The network the run was stopped for can still look fine here, so no denial is no reason
            // to go on saying that it downloads.
            checkSpeculativePolicy(countryId, attemptId, callbacks, writtenBytes, stagedRoles)
                ?: callbacks.commitPendingPhase(
                    countryId = countryId,
                    attemptId = attemptId,
                    targetPhase = OfflineDownloadPhase.WAITING_FOR_WIFI,
                    writtenBytes = writtenBytes,
                    stagedRoles = stagedRoles
                )
        }
    }

    /** Pauses a download that has no run of its own where its next one would not be let on the network. */
    suspend fun pauseWithoutRun(countryId: String, callbacks: Callbacks) {
        val idle = callbacks.currentDownload(countryId)?.takeIf { it.phase == OfflineDownloadPhase.DOWNLOADING }
        if (idle != null) checkSpeculativePolicy(countryId, idle.attemptId, callbacks)
    }

    private suspend fun resumeDownload(
        countryId: String,
        download: OfflineCountryDownload,
        callbacks: Callbacks
    ): OfflineDownloadExecutionResult {
        val preflight = checkSpeculativePolicy(countryId, download.attemptId, callbacks)
        val wasWaiting = download.phase == OfflineDownloadPhase.PAUSED_CONSERVING ||
            download.connectionRetry?.tryAtEpochMillis != null
        val resumed = if (preflight == null && wasWaiting) {
            callbacks.commitPendingPhase(
                countryId = countryId,
                attemptId = download.attemptId,
                targetPhase = OfflineDownloadPhase.DOWNLOADING
            )
        } else {
            PendingTransitionResult.Committed(download)
        }
        return when {
            preflight != null -> preflight
            resumed == PendingTransitionResult.Cancelled -> OfflineDownloadExecutionResult.CANCELLED
            resumed == PendingTransitionResult.FailedPersistence -> OfflineDownloadExecutionResult.FAILED
            else -> {
                val active = (resumed as PendingTransitionResult.Committed).download
                if (active.files.isEmpty()) {
                    callbacks.fail(countryId, active.attemptId, OfflineDownloadFailure.DAMAGED)
                } else {
                    executeTransfersAndInstall(countryId, active, callbacks)
                }
            }
        }
    }

    private suspend fun executeTransfersAndInstall(
        countryId: String,
        download: OfflineCountryDownload,
        callbacks: Callbacks
    ): OfflineDownloadExecutionResult {
        val transferResult = downloadAllFiles(countryId, download, callbacks)
        if (transferResult != null) return transferResult
        val latest = callbacks.currentDownload(countryId)
        return if (latest != null && latest.attemptId == download.attemptId) {
            callbacks.finishStaged(countryId, latest)
        } else {
            OfflineDownloadExecutionResult.CANCELLED
        }
    }

    suspend fun verifyAndInstall(
        countryId: String,
        download: OfflineCountryDownload,
        callbacks: Callbacks
    ): OfflineDownloadExecutionResult {
        callbacks.updateDownload(countryId, download.attemptId) { current ->
            current.copy(
                phase = OfflineDownloadPhase.CHECKING,
                failure = null,
                writtenBytes = current.totalBytes,
                stagedRoles = current.roles.toSet(),
                inFlightRoles = emptySet()
            )
        }
        val files = download.files
        val damagedFiles = withContext(ioDispatcher) {
            files.filter { file -> !verifyFile(file, store.stagedFileFor(file)) }
        }
        if (damagedFiles.isNotEmpty()) {
            return callbacks.failVerification(countryId, download, damagedFiles, OfflineDownloadFailure.DAMAGED)
        }
        // A failed sync must reach the attempt owner even if the worker is stopped in the meantime.
        val failure = withContext(ioDispatcher + NonCancellable) {
            val unsynced = files.filterNot(store::syncStaged)
            if (unsynced.isEmpty()) {
                null
            } else {
                callbacks.failVerification(countryId, download, unsynced, OfflineDownloadFailure.SPACE)
            }
        }
        val live = callbacks.currentDownload(countryId)
        return when {
            failure != null -> failure
            live?.attemptId != download.attemptId -> OfflineDownloadExecutionResult.CANCELLED
            else -> callbacks.installAndCommit(
                countryId = countryId,
                download = download,
                files = files,
                installedAtEpochMillis = clock.nowEpochMillis()
            )
        }
    }

    /**
     * Returns `null` when speculative transfers may run, or the result that hands the attempt back
     * to WorkManager. Battery Saver and thermal pressure pause the attempt rather than failing it,
     * like a lost unmetered connection does: the staged and partial bytes, `pending.json`, and the
     * scheduled retry all stay, so the download resumes on its own once the device stops
     * conserving. Only a download the hiker starts while conserving is refused outright.
     */
    private suspend fun checkSpeculativePolicy(
        countryId: String,
        attemptId: Long,
        callbacks: Callbacks,
        writtenBytes: Long? = null,
        stagedRoles: Set<OfflineFileRole>? = null
    ): OfflineDownloadExecutionResult? {
        val decision = tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE)
        if (decision is TileNetworkDecision.Allowed) return null
        val targetPhase = when ((decision as TileNetworkDecision.Denied).reason) {
            TileNetworkDenialReason.LOW_POWER_MODE,
            TileNetworkDenialReason.THERMAL -> OfflineDownloadPhase.PAUSED_CONSERVING

            TileNetworkDenialReason.OFFLINE,
            TileNetworkDenialReason.LOW_DATA_MODE,
            TileNetworkDenialReason.CELLULAR_SPECULATIVE -> OfflineDownloadPhase.WAITING_FOR_WIFI
        }
        return callbacks.commitPendingPhase(
            countryId = countryId,
            attemptId = attemptId,
            targetPhase = targetPhase,
            writtenBytes = writtenBytes,
            stagedRoles = stagedRoles
        ).asResult(committed = OfflineDownloadExecutionResult.RETRY_LATER)
    }

    private class TransferProgress(
        val attemptId: Long,
        val bytesByRole: MutableMap<OfflineFileRole, Long>,
        val stagedRoles: MutableSet<OfflineFileRole>,
        val initialStagedCount: Int,
        val attemptStartMonotonicMillis: Long,
        var bytesTransferredInAttempt: Long = 0L,
        /** By [OpenHikesClock.monotonicMillis], so a clock set back never stops the progress shown. */
        var lastEmitAt: Long = 0L
    ) {
        fun hasBudget(nowMonotonicMillis: Long, maxBytes: Long, maxDurationMillis: Long): Boolean {
            val elapsedMillis = (nowMonotonicMillis - attemptStartMonotonicMillis).coerceAtLeast(0L)
            return elapsedMillis < maxDurationMillis && bytesTransferredInAttempt < maxBytes
        }
    }

    private data class TransferAttemptOutcome(val status: OfflineFileTransferStatus, val policyStopped: Boolean)

    private suspend fun downloadAllFiles(
        countryId: String,
        download: OfflineCountryDownload,
        callbacks: Callbacks
    ): OfflineDownloadExecutionResult? {
        val files = download.files
        val progress = initializeTransferProgress(download.attemptId, files)
        if (!withContext(ioDispatcher) { store.hasRoomToGoOn(files) }) {
            return callbacks.fail(
                countryId = countryId,
                attemptId = progress.attemptId,
                failure = OfflineDownloadFailure.SPACE,
                writtenBytes = progress.bytesByRole.values.sum(),
                stagedRoles = progress.stagedRoles.toSet()
            )
        }
        var interruption: OfflineDownloadExecutionResult? = null
        for (file in files.filterNot { it.role in progress.stagedRoles }) {
            interruption = transferOneFile(countryId, file, progress, callbacks)
            if (interruption != null) break
            progress.stagedRoles.add(file.role)
            progress.bytesByRole[file.role] = file.byteCount
        }
        return interruption
    }

    private fun initializeTransferProgress(attemptId: Long, files: List<OfflineCountryFile>): TransferProgress {
        val bytesByRole = LinkedHashMap<OfflineFileRole, Long>(files.size)
        val stagedRoles = LinkedHashSet<OfflineFileRole>()
        for (file in files) {
            val staged = store.stagedFileFor(file)
            if (staged.isFile && staged.length() == file.byteCount) {
                bytesByRole[file.role] = file.byteCount
                stagedRoles.add(file.role)
            } else {
                val part = store.partialFileFor(file)
                bytesByRole[file.role] = if (part.isFile && part.length() in 1L until file.byteCount) {
                    part.length()
                } else {
                    0L
                }
            }
        }
        return TransferProgress(
            attemptId = attemptId,
            bytesByRole = bytesByRole,
            stagedRoles = stagedRoles,
            initialStagedCount = stagedRoles.size,
            attemptStartMonotonicMillis = clock.monotonicMillis()
        )
    }

    private suspend fun transferOneFile(
        countryId: String,
        file: OfflineCountryFile,
        progress: TransferProgress,
        callbacks: Callbacks
    ): OfflineDownloadExecutionResult? {
        val live = callbacks.currentDownload(countryId)
        val hasBudget = progress.hasBudget(clock.monotonicMillis(), maxAttemptBytes, maxAttemptDurationMillis)
        val preflight = when {
            live == null || live.attemptId != progress.attemptId -> OfflineDownloadExecutionResult.CANCELLED
            !hasBudget -> OfflineDownloadExecutionResult.CONTINUE_SLICE
            else -> checkSpeculativePolicy(
                countryId = countryId,
                attemptId = progress.attemptId,
                callbacks = callbacks,
                writtenBytes = progress.bytesByRole.values.sum(),
                stagedRoles = progress.stagedRoles.toSet()
            )
        }
        if (preflight != null) return preflight
        callbacks.updateDownload(countryId, progress.attemptId) { current ->
            current.copy(
                phase = OfflineDownloadPhase.DOWNLOADING,
                failure = null,
                writtenBytes = progress.bytesByRole.values.sum(),
                stagedRoles = progress.stagedRoles.toSet(),
                inFlightRoles = setOf(file.role)
            )
        }
        return downloadSingleFile(countryId, file, progress, callbacks)
    }

    private suspend fun downloadSingleFile(
        countryId: String,
        file: OfflineCountryFile,
        progress: TransferProgress,
        callbacks: Callbacks
    ): OfflineDownloadExecutionResult? {
        val fileBytesBefore = store.bytesOnDisk(file)
        return try {
            val outcome = streamWithPolicyWatch(countryId, file, progress, callbacks)
            resolveTransferOutcome(
                countryId = countryId,
                file = file,
                fileBytesBefore = fileBytesBefore,
                progress = progress,
                outcome = outcome,
                callbacks = callbacks
            )
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: IOException) {
            if (callbacks.currentDownload(countryId)?.attemptId != progress.attemptId) {
                OfflineDownloadExecutionResult.CANCELLED
            } else {
                progress.bytesByRole[file.role] = store.bytesOnDisk(file)
                val pause = if (ex.canComeFromAPause()) {
                    checkSpeculativePolicy(
                        countryId = countryId,
                        attemptId = progress.attemptId,
                        callbacks = callbacks,
                        writtenBytes = progress.bytesByRole.values.sum(),
                        stagedRoles = progress.stagedRoles.toSet()
                    )
                } else {
                    null
                }
                pause ?: retryOrFail(countryId, progress, callbacks, ex)
            }
        }
    }

    private suspend fun streamWithPolicyWatch(
        countryId: String,
        file: OfflineCountryFile,
        progress: TransferProgress,
        callbacks: Callbacks
    ): TransferAttemptOutcome {
        val policyStopped = AtomicBoolean(false)
        val remainingBudget = (maxAttemptBytes - progress.bytesTransferredInAttempt).coerceAtLeast(1L)
        return coroutineScope {
            val transferJob = async {
                server.downloadFile(
                    file = file,
                    partialFile = store.partialFileFor(file),
                    destinationFile = store.stagedFileFor(file),
                    maxBytesToTransfer = remainingBudget,
                    shouldContinue = {
                        !policyStopped.get() &&
                            callbacks.currentDownload(countryId)?.attemptId == progress.attemptId &&
                            progress.hasBudget(clock.monotonicMillis(), maxAttemptBytes, maxAttemptDurationMillis) &&
                            tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE).isAllowed
                    }
                ) { fileWritten ->
                    recordFileProgress(countryId, file, fileWritten, progress, callbacks)
                }
            }
            val watcherJob = launch {
                tileNetworkPolicy.conditions.collect {
                    if (!tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE).isAllowed) {
                        policyStopped.set(true)
                        transferJob.cancel()
                    }
                }
            }
            try {
                TransferAttemptOutcome(status = transferJob.await(), policyStopped = policyStopped.get())
            } catch (ex: CancellationException) {
                if (policyStopped.get() && isActive) {
                    TransferAttemptOutcome(status = OfflineFileTransferStatus.INTERRUPTED, policyStopped = true)
                } else {
                    throw ex
                }
            } catch (ex: IOException) {
                val isPaused = policyStopped.get() ||
                    !tileNetworkPolicy.decide(TileNetworkPurpose.SPECULATIVE).isAllowed
                if (isPaused && ex.canComeFromAPause()) {
                    TransferAttemptOutcome(status = OfflineFileTransferStatus.INTERRUPTED, policyStopped = true)
                } else {
                    throw ex
                }
            } finally {
                watcherJob.cancel()
            }
        }
    }

    private suspend fun resolveTransferOutcome(
        countryId: String,
        file: OfflineCountryFile,
        fileBytesBefore: Long,
        progress: TransferProgress,
        outcome: TransferAttemptOutcome,
        callbacks: Callbacks
    ): OfflineDownloadExecutionResult? = when {
        callbacks.currentDownload(countryId)?.attemptId != progress.attemptId ->
            OfflineDownloadExecutionResult.CANCELLED

        outcome.status == OfflineFileTransferStatus.COMPLETE -> null
        else -> {
            val fileBytesAfter = store.bytesOnDisk(file)
            progress.bytesByRole[file.role] = fileBytesAfter
            val advancedThisFile = fileBytesAfter > fileBytesBefore
            val hasBudget = progress.hasBudget(clock.monotonicMillis(), maxAttemptBytes, maxAttemptDurationMillis)
            val completedEarlierFileBeforeBudget = outcome.status == OfflineFileTransferStatus.INTERRUPTED &&
                !hasBudget &&
                progress.stagedRoles.size > progress.initialStagedCount
            when {
                outcome.policyStopped -> checkSpeculativePolicy(
                    countryId = countryId,
                    attemptId = progress.attemptId,
                    callbacks = callbacks,
                    writtenBytes = progress.bytesByRole.values.sum(),
                    stagedRoles = progress.stagedRoles.toSet()
                ) ?: if (advancedThisFile) {
                    continueSliceOrCancelled(countryId, progress, callbacks)
                } else {
                    OfflineDownloadExecutionResult.RETRY_LATER
                }

                outcome.status == OfflineFileTransferStatus.INTERRUPTED -> checkSpeculativePolicy(
                    countryId = countryId,
                    attemptId = progress.attemptId,
                    callbacks = callbacks,
                    writtenBytes = progress.bytesByRole.values.sum(),
                    stagedRoles = progress.stagedRoles.toSet()
                ) ?: if (advancedThisFile || completedEarlierFileBeforeBudget) {
                    continueSliceOrCancelled(countryId, progress, callbacks)
                } else {
                    retryOrFail(countryId, progress, callbacks)
                }

                advancedThisFile -> continueSliceOrCancelled(countryId, progress, callbacks)
                else -> retryOrFail(countryId, progress, callbacks)
            }
        }
    }

    /**
     * Ends the run where no more can be transferred: with another try planned when [error] can pass
     * by itself and tries are left, and failed otherwise, for space if that is what a write found
     * missing.
     */
    private suspend fun retryOrFail(
        countryId: String,
        progress: TransferProgress,
        callbacks: Callbacks,
        error: IOException? = null
    ): OfflineDownloadExecutionResult {
        val writtenBytes = progress.bytesByRole.values.sum()
        val stagedRoles = progress.stagedRoles.toSet()
        val retry = (error as? OfflineConnectionException)?.let {
            OfflineConnectionRetry.next(
                previous = callbacks.currentDownload(countryId)?.connectionRetry,
                writtenBytes = writtenBytes,
                nowEpochMillis = clock.nowEpochMillis(),
                serverWaitMillis = RetryAfterParser.parseHeaderDelayMillis(
                    headerValue = it.retryAfter,
                    nowEpochMillis = clock.nowEpochMillis(),
                    maxDelayMillis = Long.MAX_VALUE
                )
            )
        }
        return if (retry != null) {
            callbacks.commitPendingPhase(
                countryId = countryId,
                attemptId = progress.attemptId,
                targetPhase = OfflineDownloadPhase.RETRYING,
                writtenBytes = writtenBytes,
                stagedRoles = stagedRoles,
                connectionRetry = retry
            ).asResult(committed = OfflineDownloadExecutionResult.RETRY_CONNECTION)
        } else {
            val isOutOfRoom = error !is OfflineConnectionException && error?.isOutOfStorage() == true
            callbacks.fail(
                countryId = countryId,
                attemptId = progress.attemptId,
                failure = if (isOutOfRoom) OfflineDownloadFailure.SPACE else OfflineDownloadFailure.CONNECTION,
                writtenBytes = writtenBytes,
                stagedRoles = stagedRoles
            )
        }
    }

    private fun continueSliceOrCancelled(
        countryId: String,
        progress: TransferProgress,
        callbacks: Callbacks
    ): OfflineDownloadExecutionResult {
        callbacks.updateDownload(countryId, progress.attemptId) {
            it.copy(
                phase = OfflineDownloadPhase.DOWNLOADING,
                writtenBytes = progress.bytesByRole.values.sum(),
                inFlightRoles = emptySet()
            )
        }
        return if (callbacks.currentDownload(countryId)?.attemptId == progress.attemptId) {
            OfflineDownloadExecutionResult.CONTINUE_SLICE
        } else {
            OfflineDownloadExecutionResult.CANCELLED
        }
    }

    private fun recordFileProgress(
        countryId: String,
        file: OfflineCountryFile,
        fileWritten: Long,
        progress: TransferProgress,
        callbacks: Callbacks
    ) {
        val clamped = fileWritten.coerceAtMost(file.byteCount)
        val previous = progress.bytesByRole[file.role] ?: 0L
        progress.bytesTransferredInAttempt += (clamped - previous).coerceAtLeast(0L)
        progress.bytesByRole[file.role] = clamped
        val now = clock.monotonicMillis()
        if (now - progress.lastEmitAt >= PROGRESS_THROTTLE_MILLIS || clamped >= file.byteCount) {
            progress.lastEmitAt = now
            callbacks.updateDownload(countryId, progress.attemptId) { current ->
                current.copy(
                    phase = OfflineDownloadPhase.DOWNLOADING,
                    writtenBytes = progress.bytesByRole.values.sum(),
                    stagedRoles = progress.stagedRoles.toSet(),
                    inFlightRoles = setOf(file.role)
                )
            }
        }
    }

    companion object {
        const val PROGRESS_THROTTLE_MILLIS = 500L
        const val DEFAULT_MAX_ATTEMPT_BYTES = 256L * 1024L * 1024L
        const val DEFAULT_MAX_ATTEMPT_DURATION_MILLIS = 8L * 60L * 1_000L
    }
}

/**
 * Whether losing Wi-Fi, or the run being stopped for Battery Saver, can be what ended the transfer.
 * What a server answered, and a disk that takes no more, stand whatever the network does meanwhile.
 */
private fun IOException.canComeFromAPause(): Boolean = this is OfflineConnectionException && !isServerError

private fun OfflineCountryStore.bytesOnDisk(file: OfflineCountryFile): Long {
    val staged = stagedFileFor(file)
    if (staged.isFile && staged.length() == file.byteCount) return file.byteCount
    val part = partialFileFor(file)
    return if (part.isFile && part.length() in 1L until file.byteCount) part.length() else 0L
}

private suspend fun OfflineCountryDownloadExecutor.Callbacks.fail(
    countryId: String,
    attemptId: Long,
    failure: OfflineDownloadFailure,
    writtenBytes: Long? = null,
    stagedRoles: Set<OfflineFileRole>? = null
): OfflineDownloadExecutionResult = if (failDownload(countryId, attemptId, failure, writtenBytes, stagedRoles)) {
    OfflineDownloadExecutionResult.FAILED
} else {
    OfflineDownloadExecutionResult.CANCELLED
}

private fun OfflineCountryDownloadExecutor.PendingTransitionResult.asResult(
    committed: OfflineDownloadExecutionResult
): OfflineDownloadExecutionResult = when (this) {
    is OfflineCountryDownloadExecutor.PendingTransitionResult.Committed -> committed
    OfflineCountryDownloadExecutor.PendingTransitionResult.Cancelled -> OfflineDownloadExecutionResult.CANCELLED
    OfflineCountryDownloadExecutor.PendingTransitionResult.FailedPersistence -> OfflineDownloadExecutionResult.FAILED
}
