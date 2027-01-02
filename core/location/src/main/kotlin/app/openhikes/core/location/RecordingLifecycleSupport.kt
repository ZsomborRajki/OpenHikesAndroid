package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.HikeClockUse
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.RecordingStopName
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.FailedRecordingStop
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.LocationFixPolicy
import app.openhikes.core.model.RecordingDistanceAccumulator
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingFixPolicy
import app.openhikes.core.model.RecordingFixWindow
import app.openhikes.core.model.RecordingMotionState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.SettledRecordingStop
import app.openhikes.core.model.TrackJournalSession
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Encapsulates recording lifecycle transitions: session activation, fix ingestion, pause/resume,
 * stop/retry finalization, and discard cleanup.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class RecordingLifecycleSupport(
    private val runtime: RecordingSessionRuntime,
    private val autoPauseSupport: RecordingAutoPauseSupport,
    private val liveTrailMatcher: RecordingLiveTrailMatcher,
    private val locationOffPause: RecordingLocationOffPause,
    private val startTownNamer: RecordingStartTownNamer,
    private val titleWords: RecordingTitleWords,
    private val clock: HikeClock,
    private val hikeRepository: HikeRepository,
    private val locationFeed: LocationFeed,
    private val motionFeed: MotionFeed,
    private val barometerFeed: BarometerFeed,
    private val journal: TrackJournal,
    private val journalQueue: SerialTaskQueue,
    serviceBridge: RecordingServiceBridge,
    private val hikeReminderController: HikeReminderController,
    private val defaultDispatcher: CoroutineDispatcher,
    private val libraryStorage: LibraryStorage,
    private val keepUntilLibraryOpens: suspend (PendingPreparedSave) -> Result<Hike>
) {
    private val registrationGuard = RecordingRegistrationGuard(
        runtime = runtime,
        autoPauseSupport = autoPauseSupport,
        liveTrailMatcher = liveTrailMatcher,
        clock = clock,
        locationFeed = locationFeed,
        journal = journal,
        journalQueue = journalQueue,
        serviceBridge = serviceBridge
    )

    suspend fun activateSessionIfPossible() {
        val current = runtime.stateFlow.value
        if (!runtime.startRequested || current.sessionId != null || runtime.activeActivationId != null) return
        activateSession()
    }

    private suspend fun activateSession() {
        val activationId = UUID.randomUUID().toString()
        runtime.activeActivationId = activationId
        try {
            if (!verifyFineLocationPermission()) return
            if (journal.holdsUnsavedSession()) {
                throw TrackJournalException.Io("An unsaved recording waits in the journal")
            }
            // On a launch that could not open the library, the journal alone carries the recording:
            // a draft made in the stand-in would be gone at the next launch, and the library's own
            // drafts cannot be read, let alone swept.
            val claimsDraft = libraryStorage.isDurable()
            if (claimsDraft) hikeRepository.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = null)
            startAndClaimDraft(activationId, claimsDraft)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: TrackJournalException) {
            failActivationIfWanted(activationId, error)
        } catch (error: IllegalStateException) {
            failActivationIfWanted(activationId, error)
        } finally {
            if (runtime.activeActivationId == activationId) {
                runtime.activeActivationId = null
            }
            if (runtime.stateFlow.value.sessionId == null) clock.release(HikeClockUse.RECORDING)
        }
    }

    suspend fun takeBackStart() = registrationGuard.settleBrokenStart(::discard)

    private fun failActivationIfWanted(activationId: String, error: Throwable) {
        if (isActivationStillWanted(activationId)) {
            runtime.fail(error.toStorageFailure("Unable to start recording"), endLocationUpdates = false)
        }
    }

    /** A fix is also proof enough that Location is back on, should the word of it be late. */
    suspend fun acceptFix(fix: LocationFix, receivedAtMillis: Long = clock.now().toEpochMilli()) {
        if (!locationFeed.isLocationOff.value) locationCameBack()
        autoPauseSupport.showWhatTheCutLeft()
        val currentState = runtime.stateFlow.value
        when {
            currentState.phase == RecordingPhase.PAUSED -> {
                if (autoPauseSupport.isAutoPaused) {
                    autoPauseSupport.observeWhilePaused(fix, receivedAtMillis)
                } else {
                    hikeReminderController.recordingObserved(fix)
                }
            }
            currentState.isCapturingFixes && runtime.fixWindow?.admits(fix.timestampEpochMillis) == true -> {
                processLiveFix(fix, receivedAtMillis)
            }
        }
    }

    private suspend fun processLiveFix(fix: LocationFix, receivedAtMillis: Long) {
        val isCurrent = LocationFixPolicy.accepts(
            fix = fix,
            maximumAgeSeconds = LocationFixPolicy.FOREGROUND_MAXIMUM_AGE_SECONDS,
            nowEpochMillis = receivedAtMillis
        )
        if (isCurrent) runtime.latestHorizontalAccuracyMeters = fix.horizontalAccuracyMeters
        val previous = runtime.lastAcceptedPoint
        val isAfterLocationOff = previous != null &&
            fix.locationOffAtElapsedMillis != runtime.lastAcceptedLocationOffAtMillis
        // The way here from before Location went off was not seen, so it says nothing of this fix.
        val isKept = (previous == null || fix.timestampEpochMillis > previous.timestampEpochMillis) &&
            RecordingFixPolicy.accepts(
                fix = fix,
                afterPrevious = previous.takeUnless { isAfterLocationOff },
                motionState = runtime.latestMotionState,
                nowEpochMillis = receivedAtMillis
            )
        val fusedElevation = if (isKept) runtime.elevationFilter.elevation(fix) else null
        val barometricElevation = fusedElevation.takeIf { runtime.elevationFilter.isBarometric }
        val pausedNow = isCurrent && autoPauseSupport.observeWhileRecording(fix, barometricElevation)
        if (!pausedNow) {
            if (!isKept) {
                runtime.publishSnapshots()
            } else {
                runtime.lastAcceptedLocationOffAtMillis = fix.locationOffAtElapsedMillis
                var flags = RecordingPointFlags.NONE
                if (runtime.pendingResumeFlag || isAfterLocationOff) {
                    flags = flags or RecordingPointFlags.RESUMED
                    runtime.pendingResumeFlag = false
                }
                // No stillness mark: the phone's stillness is the absence of steps and movement,
                // which a smooth roll or ride can also be. It serves Auto-Pause alone, because a
                // wrong mark would let the distance drop ground the hiker covered (iOS marks
                // points from Core Motion's own confident answer, which Android has no match for).
                if (runtime.latestMotionState == RecordingMotionState.NON_PEDESTRIAN) {
                    flags = flags or RecordingPointFlags.NON_PEDESTRIAN
                }
                keepAcceptedPoint(
                    RecordingPoint(
                        latitude = fix.latitude,
                        longitude = fix.longitude,
                        timestampEpochMillis = fix.timestampEpochMillis,
                        horizontalAccuracyMeters = fix.horizontalAccuracyMeters,
                        elevationMeters = fusedElevation,
                        courseDegrees = LocationFixPolicy.course(fix),
                        speedMps = fix.speedMps?.takeIf { it.isFinite() && it >= 0.0 },
                        flags = flags
                    )
                )
            }
        }
    }

    /**
     * A recording cut off with its process comes back paused, which only this process knows: the
     * hiker's own Pause is what writes it down, or the next launch would go on recording.
     */
    fun pause() {
        val current = runtime.stateFlow.value
        when {
            autoPauseSupport.isAutoPaused -> {
                autoPauseSupport.takeOverAsManualPause()
                locationOffPause.pauseJournal(clock.now().toEpochMilli(), byHiker = true)
            }
            current.isCapturingFixes || current.isLocationOff -> pauseCapture(current)
            current.phase == RecordingPhase.PAUSED && current.recoveryState is RecordingRecoveryState.NeedsDecision ->
                locationOffPause.pauseJournal(clock.now().toEpochMilli(), reopens = true, byHiker = true)
        }
    }

    private fun pauseCapture(current: RecordingSessionState) {
        autoPauseSupport.reset()
        liveTrailMatcher.cancelLiveMatching(clearWindow = false)
        liveTrailMatcher.cancelPrefetches()
        val pausedAtMillis = clock.now().toEpochMilli()
        runtime.hasParkedPausedSensors = false
        hikeReminderController.recordingDidPause(
            anchor = runtime.lastAcceptedPoint?.coordinate,
            pausedAtEpochMillis = pausedAtMillis
        )
        runtime.stateFlow.value = current.movedTo(RecordingPhase.PAUSED)
        parkPausedSensors()
        runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
        locationOffPause.pauseJournal(pausedAtMillis, byHiker = true)
    }

    /** Location is back on: a recording that waited for it goes on, in the service still running for it. */
    suspend fun locationCameBack() {
        if (runtime.stateFlow.value.isLocationOff) resume(isServiceRunning = true)
    }

    fun parkPausedSensors() {
        runtime.hasParkedPausedSensors = true
        motionFeed.stop()
        barometerFeed.stop()
        val hasFineLocation = locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE
        if (hasFineLocation && hikeReminderController.isWatchingPausedRecording) {
            val watchProfile = RecordingEnergyProfile.PausedWatch
            val registration = if (locationFeed.activeProfile.value == null) {
                locationFeed.startUpdates(watchProfile)
            } else {
                locationFeed.updateProfile(watchProfile)
            }
            if (registration.isTaken) {
                runtime.publishEnergyProfile(watchProfile)
            } else {
                locationFeed.stopUpdates()
            }
        } else {
            locationFeed.stopUpdates()
        }
    }

    fun stopWatchingPausedRecording() {
        val current = runtime.stateFlow.value
        if (current.phase == RecordingPhase.PAUSED && !current.isAutoPaused && runtime.hasParkedPausedSensors) {
            parkPausedSensors()
        }
    }

    /**
     * Goes on from a pause. With Location off there is nothing to go on with: a recording that
     * already waits for it goes on waiting, and any other begins to.
     *
     * Without access to location the hiker's own pause stays as it was, on disk too, and says why
     * ([RecordingSessionState.failure]). So it does when Android refuses the service, which is asked
     * for before anything changes, unless it is already running ([isServiceRunning]): a recording going
     * on by itself must not ask again. A reminder to resume goes away only once the recording goes
     * on, so that after a refusal it can be tapped again.
     *
     * The pause gets to disk first. One that cannot has ended the recording and its service, and it
     * stays ended, as the hiker is told, until they resume it from there.
     */
    suspend fun resume(isServiceRunning: Boolean = false) {
        if (runtime.stateFlow.value.phase != RecordingPhase.PAUSED) return
        journalQueue.drain()
        val current = runtime.stateFlow.value
        val waitsAlready = current.isLocationOff && locationFeed.isLocationOff.value
        if (current.phase != RecordingPhase.PAUSED || waitsAlready) return
        // Cleared first, so that a second refusal is felt like the first.
        runtime.stateFlow.value = current.copy(failure = null)
        val refusal = registrationGuard.refusalToGoOn(current, isServiceRunning)
        if (refusal != null) {
            runtime.stateFlow.value = runtime.stateFlow.value.copy(failure = refusal)
        } else {
            autoPauseSupport.reset()
            runtime.hasParkedPausedSensors = false
            if (verifyFineLocationPermission(endOnFail = true)) {
                val resumedAtMillis = clock.now().toEpochMilli()
                val goesOn = runtime.writeJournal("Resume failed") {
                    journal.reopenForAppending()
                    journal.resume(resumedAtMillis)
                }
                if (goesOn) activateResumedSession(resumedAtMillis)
            }
        }
    }

    private suspend fun activateResumedSession(resumedAtMillis: Long) {
        runtime.failedStop = null
        val carriedElevation = runtime.lastAcceptedPoint?.elevationMeters
            ?: runtime.tracePoints.lastOrNull { it.elevationMeters != null }?.elevationMeters
        runtime.pendingResumeFlag = true
        runtime.lastAcceptedPoint = null
        runtime.fixWindow?.reopen(resumedAtMillis) ?: run { runtime.fixWindow = RecordingFixWindow(resumedAtMillis) }
        val nextPhase = if (runtime.tracePoints.isEmpty()) RecordingPhase.WAITING_FOR_FIX else RecordingPhase.RECORDING
        runtime.stateFlow.value = runtime.stateFlow.value.copy(
            phase = nextPhase,
            isAutoPaused = false,
            isLocationOff = false,
            recoveryState = RecordingRecoveryState.Absent,
            failure = null,
            isLocationConfirmed = false
        )
        if (!registrationGuard.startLocation(pauseJournalOnFailure = true)) return
        hikeReminderController.recordingDidResume()
        runtime.elevationFilter.restart(elevationMeters = carriedElevation)
        locationOffPause.startSensorsOrBegin(resumedAtMillis)
        runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
    }

    suspend fun settledStopDecision(expectedSessionId: String? = null): SettledRecordingStop? {
        val current = runtime.stateFlow.value
        val sessionId = current.sessionId
        val matchesExpected = expectedSessionId == null || sessionId == expectedSessionId
        if (!current.isStoppable || sessionId == null || !matchesExpected) return null
        val step = resolveSettledStopStepLocked(sessionId)
        val settledState = runtime.stateFlow.value
        return if (settledState.isStoppable && settledState.sessionId == sessionId) {
            SettledRecordingStop(sessionId = sessionId, step = step, typedName = runtime.failedStop?.typedName())
        } else {
            null
        }
    }

    private suspend fun resolveSettledStopStepLocked(sessionId: String): RecordingStopStep {
        val hasLiveDrawableLeg = RecordingPreparation.hasDrawableRouteLeg(runtime.tracePoints)
        val holdsKeepsakes = mayHoldKeepsakes(sessionId)
        return if (hasLiveDrawableLeg) {
            RecordingStopStep.resolve(hasDrawableLeg = true, holdsKeepsakes = holdsKeepsakes)
        } else {
            journalQueue.drain()
            runCatching {
                val points = journal.loadSession()?.points.orEmpty()
                RecordingPreparation.hasDrawableLeg(RecordingPreparation.normalizedPoints(points))
            }.fold(
                onSuccess = { hasDrawableLeg ->
                    RecordingStopStep.resolve(hasDrawableLeg = hasDrawableLeg, holdsKeepsakes = holdsKeepsakes)
                },
                onFailure = { RecordingStopStep.CONFIRM_DISCARD }
            )
        }
    }

    /**
     * Whether the recording draft may hold photos or places. A draft that cannot be read counts as
     * holding them: only a positively read, empty draft may end without asking, so a failed lookup
     * leads Stop to confirm the discard, keeping the journal and draft until the hiker retries Stop
     * or confirms.
     *
     * On a launch that could not open the library, the stand-in reads every draft as missing. A
     * session this launch started has no draft anywhere and could take no photo or place; one it
     * recovered may have a draft in the library, which then counts as holding them.
     */
    private suspend fun mayHoldKeepsakes(sessionId: String): Boolean {
        if (!libraryStorage.isDurable()) return runtime.hasUnreadableDraft
        return runCatching {
            val hike = hikeRepository.observeHike(HikeId(sessionId)).first()
            hike != null && (hike.places.isNotEmpty() || hike.hasPhotos)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            true
        }
    }

    /**
     * Stops, as [RecordingController.stop] says. After a Stop that could not be written the hike still
     * ended then ([RecordingSessionRuntime.failedStop]), and keeps that Stop's name if this one has none.
     */
    suspend fun stop(customName: String?, offeredTitle: String?, expectedSessionId: String? = null): Result<Hike> {
        val current = runtime.stateFlow.value
        val matchesExpected = expectedSessionId == null || current.sessionId == expectedSessionId
        val canStop = current.isStoppable &&
            current.sessionId != null &&
            current.sessionStartedAtEpochMillis != null &&
            matchesExpected
        return if (!canStop) {
            Result.failure(IllegalStateException("No matching active recording is ready to stop."))
        } else {
            val (name, title) = runtime.namesForStop(customName, offeredTitle)
            executeStop(current, name, title, runtime.failedStop?.endedAtEpochMillis)
        }
    }

    /** The Stop that could not be written, once more: the hike ended then, not when this one succeeds. */
    suspend fun stopAgain(failed: FailedRecordingStop): Result<Hike> =
        executeStop(runtime.stateFlow.value, failed.customName, failed.offeredTitle, failed.endedAtEpochMillis)

    private suspend fun executeStop(
        current: RecordingSessionState,
        customName: String?,
        offeredTitle: String?,
        endedAtEpochMillis: Long? = null
    ): Result<Hike> {
        runtime.lastOfferedTitle = offeredTitle
        runtime.stateFlow.value = current.movedTo(RecordingPhase.SAVING)
        autoPauseSupport.reset()
        hikeReminderController.recordingDidEnd()
        liveTrailMatcher.cancelLiveMatching(clearWindow = false)
        liveTrailMatcher.cancelPrefetches()
        runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
        journalQueue.drain()
        locationFeed.stopUpdates()
        motionFeed.stop()
        barometerFeed.stop()

        val endedAtMillis = endedAtEpochMillis ?: clock.now().toEpochMilli()
        val resolvedTitle = offeredTitle?.takeIf(String::isNotBlank) ?: current.draftTitle
        val resolvedCustomName = RecordingStopName.typed(customName.orEmpty(), offeredTitle)
        return try {
            journal.reopenForAppending()
            journal.finish(
                atEpochMillis = endedAtMillis,
                title = resolvedTitle,
                customName = resolvedCustomName
            )
            val session = journal.readStoppedSession()?.takeUnless { it.metadata.isSettled }
                ?: throw TrackJournalException.Io("Missing track journal at Stop")
            finishPreparedSession(
                session = session,
                customName = resolvedCustomName
            )
        } catch (error: TrackJournalException) {
            val stop = FailedRecordingStop(customName, offeredTitle, endedAtMillis)
            runtime.failedStop = stop
            runtime.fail(error.toStorageFailure("Stop failed").copy(failedStop = stop), endLocationUpdates = false)
            Result.failure(error)
        }
    }

    suspend fun retrySave(): Result<Hike> {
        val pending = runtime.pendingPreparedSave
            ?: return Result.failure(IllegalStateException("No failed recording save is ready to retry."))
        runtime.stateFlow.value = runtime.stateFlow.value.copy(phase = RecordingPhase.SAVING, failure = null)
        return persistPreparedSave(pending)
    }

    /**
     * Ends the session and deletes its journal, then its draft, returning `true` only once both
     * are gone. The journal goes first: if the draft then fails, a relaunch finds no session to
     * restore and sweeps the owned draft as an orphan. Any failure keeps the session, with its id,
     * as [RecordingFailure.Discard] so the hiker is told and the same discard can be retried.
     */
    suspend fun discard(): Boolean {
        runtime.activeActivationId = null
        runtime.startRequested = false
        // The hiker chose to discard: a save left waiting for a retry is no longer wanted, and if
        // the cleanup fails the session must offer finishing the discard, never Retry Save.
        runtime.pendingPreparedSave = null
        val sessionId = runtime.stateFlow.value.sessionId
        autoPauseSupport.reset()
        hikeReminderController.recordingDidEnd()
        liveTrailMatcher.cancelLiveMatching(clearWindow = true)
        liveTrailMatcher.cancelPrefetches()
        locationFeed.stopUpdates()
        motionFeed.stop()
        barometerFeed.stop()
        journalQueue.drain()
        val failure = deleteStoredSession(sessionId)
        return if (failure == null) {
            runtime.resetSession()
            true
        } else {
            runtime.fail(
                RecordingFailure.Discard(failure.message ?: "Unable to discard recording"),
                endLocationUpdates = false
            )
            false
        }
    }

    private suspend fun deleteStoredSession(sessionId: String?): Throwable? = try {
        journal.discard()
        sessionId?.let { hikeRepository.deleteRecordingDraft(HikeId(it)).exceptionOrNull() }
    } catch (error: TrackJournalException) {
        error
    }

    suspend fun finishPreparedSession(session: TrackJournalSession, customName: String?): Result<Hike> {
        val pending = prepareSave(session, customName, offeredTitle = runtime.lastOfferedTitle)
        if (pending == null) {
            runtime.fail(RecordingFailure.TooShort, endLocationUpdates = false)
            return Result.failure(IllegalStateException("Recording has fewer than two points."))
        }
        runtime.dominantTrailName = pending.prepared.matchedTrailName ?: runtime.dominantTrailName
        return if (libraryStorage.isDurable()) {
            runtime.pendingPreparedSave = pending
            persistPreparedSave(pending)
        } else {
            keepUntilLibraryOpens(pending)
        }
    }

    /**
     * Prepares [session] as its save does, or `null` for a recording too short to save. The name is
     * [offeredTitle], the one the stop sheet showed, even when the start's town or a trail the save
     * matched would say more by now. Only a Stop that showed no name, from the Quick Settings tile
     * or the watch, takes whatever has arrived.
     */
    suspend fun prepareSave(
        session: TrackJournalSession,
        customName: String?,
        offeredTitle: String?
    ): PendingPreparedSave? {
        val startedAt = session.metadata.startedAtEpochMillis
        val normalized = RecordingPreparation.normalizedPoints(session.points)
        val graph = liveTrailMatcher.loadGraphForSave(normalized)
        val gapDistances = if (graph != null) liveTrailMatcher.collectGapDistances(normalized) else emptyMap()
        val prepResult = withContext(defaultDispatcher) {
            RecordingPreparation.prepareForSave(
                points = normalized,
                startedAtEpochMillis = startedAt,
                graph = graph,
                gapDistances = gapDistances
            )
        }
        if (prepResult !is RecordingPreparationResult.Success) return null
        val prepared = prepResult.prepared
        val title = offeredTitle?.takeIf(String::isNotBlank)
            ?: liveTrailMatcher.suggestedTitleForSave(
                prepared,
                town = startTownNamer.town(session.metadata.sessionId)
            )
            ?: session.metadata.title
            ?: RecordingTitle.defaultTitle(startedAt, titleWords)
        return PendingPreparedSave(
            session = session,
            prepared = prepared,
            title = title,
            customName = customName
        )
    }

    private suspend fun startAndClaimDraft(activationId: String, claimsDraft: Boolean) {
        val sessionId = UUID.randomUUID().toString()
        val seed = runtime.carriedSeed
        clock.hold(
            HikeClockUse.RECORDING,
            from = seed?.clockMark,
            notBeforeEpochMillis = seed?.points?.lastOrNull()?.timestampEpochMillis ?: 0L
        )
        val activatedAtMillis = clock.now().toEpochMilli()
        // A recording that takes over from a walk is that hike's, from when it began: its date,
        // default name and clock count from there.
        val startedAtMillis = seed?.startedAtEpochMillis ?: activatedAtMillis
        val draftTitle = RecordingTitle.defaultTitle(startedAtMillis, titleWords)
        // A start is let through only once no unsaved hike waits in the journal (the engine settles
        // it first), so this never replaces one; should one be there all the same, the journal
        // refuses to start and the start fails.
        // The carried points go into the journal in the same call that opens it, so a crash a moment
        // later recovers a recording that has them: there is no second write to lose.
        journal.start(
            sessionId = sessionId,
            startedAtEpochMillis = startedAtMillis,
            title = draftTitle,
            carryingPoints = seed?.points.orEmpty()
        )
        runtime.sessionOpenedByStart = sessionId
        if (!isActivationStillWanted(activationId)) {
            runCatching { journal.discardIfSessionIs(sessionId) }
            return
        }
        // On a launch that could not open the library, the journal alone carries the recording.
        if (claimsDraft && !claimDraft(activationId, sessionId, startedAtMillis, draftTitle)) return
        runtime.carriedSeed = null
        initializeActiveSession(sessionId, startedAtMillis, activatedAtMillis, draftTitle, seed)
    }

    /**
     * Makes the library's draft of the session the journal has just opened. When it cannot, or the
     * start is no longer wanted by then, lets both go again, and says why if the start still is.
     */
    private suspend fun claimDraft(
        activationId: String,
        sessionId: String,
        startedAtMillis: Long,
        draftTitle: String
    ): Boolean {
        val draftResult = unforeseenAsFailure {
            hikeRepository.createOrClaimRecordingDraft(HikeId(sessionId), startedAtMillis, draftTitle)
        }
        val claimed = draftResult.isSuccess && isActivationStillWanted(activationId)
        if (!claimed) {
            runCatching { journal.discardIfSessionIs(sessionId) }
            if (draftResult.isSuccess) runCatching { hikeRepository.deleteRecordingDraft(HikeId(sessionId)) }
            if (isActivationStillWanted(activationId)) {
                runtime.fail(
                    RecordingFailure.Save(draftResult.exceptionOrNull()?.message ?: "Draft creation failed"),
                    endLocationUpdates = false
                )
            }
        }
        return claimed
    }

    private fun verifyFineLocationPermission(endOnFail: Boolean = false): Boolean {
        val missing = locationFeed.missingAccess() ?: return true
        runtime.fail(missing, endLocationUpdates = endOnFail)
        return false
    }

    private suspend fun persistPreparedSave(pending: PendingPreparedSave): Result<Hike> {
        val sessionId = pending.session.metadata.sessionId
        val endedAt = pending.session.metadata.endedAtEpochMillis ?: clock.now().toEpochMilli()
        val result = hikeRepository.finalizeRecordingDraft(
            hikeId = HikeId(sessionId),
            title = pending.title,
            customName = pending.customName,
            startedAtEpochMillis = pending.session.metadata.startedAtEpochMillis,
            endedAtEpochMillis = endedAt,
            prepared = pending.prepared
        )
        return result.fold(
            onSuccess = { saved ->
                // Marked saved first: a journal whose deletion then fails is let go of at the next
                // launch, never saved again over a rename, an edit or a deletion made since.
                runCatching { journal.markSaved(sessionId) }
                runCatching { journal.discard() }
                runtime.resetSession(preserveCompletedSave = true)
                runtime.completedSaveFlow.value = CompletedRecordingSave(
                    sessionId = sessionId,
                    hikeId = saved.hike.id,
                    generation = saved.generation
                )
                Result.success(saved.hike)
            },
            onFailure = { error ->
                runtime.fail(RecordingFailure.Save(error.message ?: "Unable to save hike"), endLocationUpdates = false)
                Result.failure(error)
            }
        )
    }

    private suspend fun initializeActiveSession(
        sessionId: String,
        startedAtMillis: Long,
        activatedAtMillis: Long,
        draftTitle: String,
        seed: RecordingSeed?
    ) {
        autoPauseSupport.beginSession()
        liveTrailMatcher.reset()
        runtime.elevationFilter.restart(elevationMeters = null)
        runtime.pendingPreparedSave = null
        runtime.lastOfferedTitle = null
        runtime.pendingResumeFlag = false
        runtime.lastAcceptedPoint = null
        runtime.latestHorizontalAccuracyMeters = null
        runtime.fixWindow = RecordingFixWindow(activatedAtMillis)
        runtime.accumulator = RecordingDistanceAccumulator()
        runtime.clearTracePoints()
        synchronized(runtime.recentAcceptedPoints) { runtime.recentAcceptedPoints.clear() }
        // A start carrying a walk's ground is drawing from its first second, so it is published as
        // recording at once: passing through waiting for a fix would read as a first fix it never had.
        val carriesPoints = seed?.points?.isNotEmpty() == true
        runtime.recoverySettled = true
        runtime.stateFlow.value = RecordingSessionState(
            phase = if (carriesPoints) RecordingPhase.RECORDING else RecordingPhase.WAITING_FOR_FIX,
            sessionId = sessionId,
            sessionStartedAtEpochMillis = startedAtMillis,
            draftTitle = draftTitle,
            libraryUnavailable = runtime.libraryUnavailable,
            recoverySettled = true
        )
        seed?.let(::adoptCarriedSeed)
        if (!registrationGuard.startForegroundService()) {
            registrationGuard.settleRefusedStart(carriesPoints, ::discard)
            return
        }
        if (!registrationGuard.startLocation(pauseJournalOnFailure = true)) return
        locationOffPause.startSensorsOrBegin(activatedAtMillis)
        runtime.publishSnapshots()
    }

    /**
     * Takes the session just made on from the points it was started with, already in its journal,
     * the way recovery takes on the points it reads back: distance, line, timer, widget and watch
     * all show the ground walked from the first second.
     *
     * The first live fix then opens a segment of its own, as a fix after a resume does: the leg
     * from where the hiker left the trail to where they stand now was not seen, so it is neither
     * distance nor trail ([app.openhikes.core.model.RouteBoundary]). The heights carried are the
     * trail's own, so the elevation filter carries on from the last of them.
     */
    private fun adoptCarriedSeed(seed: RecordingSeed) {
        val points = seed.points
        if (points.isEmpty()) return
        // The session was published as recording already (see the start), so the first
        // notification, widget and watch update say so rather than *Finding GPS* for a session that
        // has its line.
        liveTrailMatcher.rebuildFromNormalized(points)
        runtime.rebuildLiveState(points)
        // The town is the one the hike started in, not the one where recording took it on.
        runtime.stateFlow.value.sessionId?.let { sessionId ->
            startTownNamer.nameStart(sessionId, points.first().coordinate)
        }
        runtime.lastAcceptedPoint = null
        runtime.pendingResumeFlag = true
        runtime.elevationFilter.restart(
            elevationMeters = points.lastOrNull { it.elevationMeters != null }?.elevationMeters
        )
    }

    fun applyEnergyProfileChange(isAutoPaused: Boolean, pauseJournalOnFailure: Boolean = true): Boolean =
        registrationGuard.applyEnergyProfileChange(isAutoPaused, pauseJournalOnFailure)

    private fun keepAcceptedPoint(point: RecordingPoint) {
        val previousDistance = runtime.accumulator.distanceMeters
        runtime.accumulator.append(point)
        hikeReminderController.recordingObservedStillness(
            isStationary = runtime.accumulator.isStationary,
            atEpochMillis = clock.now().toEpochMilli()
        )
        val distanceDelta = (runtime.accumulator.distanceMeters - previousDistance).coerceAtLeast(0.0)
        runtime.lastAcceptedPoint = point
        runtime.recordRecentPoint(point)
        runtime.latestHorizontalAccuracyMeters = point.horizontalAccuracyMeters
        runtime.appendTracePoint(point.toRouteCoordinate())
        val currentState = runtime.stateFlow.value
        // Asks once per recording; a walk that carried points in has asked about its first already.
        currentState.sessionId?.let { sessionId -> startTownNamer.nameStart(sessionId, point.coordinate) }
        if (currentState.phase != RecordingPhase.RECORDING) {
            runtime.stateFlow.value = currentState.copy(phase = RecordingPhase.RECORDING)
        }
        liveTrailMatcher.onAcceptedPoint(point, distanceDelta)
        journalQueue.enqueue {
            runtime.writeJournal("Failed to journal track point") { journal.append(point) }
        }
        if (!applyEnergyProfileChange(isAutoPaused = false)) return
        runtime.publishSnapshots()
    }

    private fun isActivationStillWanted(activationId: String): Boolean = runtime.activeActivationId == activationId &&
        runtime.startRequested &&
        runtime.stateFlow.value.sessionId == null
}

@Suppress("LongParameterList")
private class RecordingRegistrationGuard(
    private val runtime: RecordingSessionRuntime,
    private val autoPauseSupport: RecordingAutoPauseSupport,
    private val liveTrailMatcher: RecordingLiveTrailMatcher,
    private val clock: OpenHikesClock,
    private val locationFeed: LocationFeed,
    private val journal: TrackJournal,
    private val journalQueue: SerialTaskQueue,
    private val serviceBridge: RecordingServiceBridge
) {
    /** Asks for fixes, for a recording whose service runs. */
    suspend fun startLocation(pauseJournalOnFailure: Boolean): Boolean {
        val profile = runtime.computeEnergyProfile(isAutoPaused = false)
        val registrationFailure = locationFeed.startUpdates(profile).toRecordingFailure()
        return if (registrationFailure == null) {
            runtime.publishEnergyProfile(profile)
            true
        } else {
            handleActivationFailure(registrationFailure, pauseJournalOnFailure)
            false
        }
    }

    fun applyEnergyProfileChange(isAutoPaused: Boolean, pauseJournalOnFailure: Boolean = true): Boolean {
        val current = runtime.stateFlow.value
        val active = current.isCapturingFixes || isAutoPaused
        val profile = runtime.computeEnergyProfile(isAutoPaused)
        val failure = if (active) locationFeed.updateProfile(profile).toRecordingFailure() else null
        return if (failure == null) {
            if (active) runtime.publishEnergyProfile(profile)
            true
        } else {
            resetForLocationFailure()
            if (pauseJournalOnFailure) {
                val pausedAtMillis = clock.now().toEpochMilli()
                journalQueue.enqueue { journal.pauseSafely(pausedAtMillis) }
            }
            runtime.fail(failure, endLocationUpdates = true)
            false
        }
    }

    /**
     * What keeps the hiker's own pause in [current] as it is, or `null` with the service running. A
     * recording that paused by itself has no such pause to stay in: it fails without location access.
     */
    suspend fun refusalToGoOn(current: RecordingSessionState, isServiceRunning: Boolean): RecordingFailure? {
        val missingAccess = locationFeed.missingAccess()
        return when {
            missingAccess != null -> missingAccess.takeUnless { current.isAutoPaused || current.isLocationOff }
            isServiceRunning || startForegroundService() -> null
            else -> RecordingFailure.ResumeRefused
        }
    }

    /**
     * Android refused the service to a recording just begun. One that holds the ground a walk covered
     * is kept, paused as after a refused Resume; one that holds nothing yet is taken back, journal
     * and draft, so that no empty recording comes of a Start that failed.
     *
     * To its end though the screen that asked is gone, or it would look recorded and not be.
     */
    suspend fun settleRefusedStart(carriesPoints: Boolean, discard: suspend () -> Boolean) =
        withContext(NonCancellable) {
            if (carriesPoints) {
                liveTrailMatcher.cancelLiveMatching(clearWindow = false)
                liveTrailMatcher.cancelPrefetches()
                journal.pauseSafely(clock.now().toEpochMilli())
                runtime.stateFlow.value = runtime.stateFlow.value.movedTo(RecordingPhase.PAUSED)
                    .copy(failure = RecordingFailure.TakeOverRefused)
                runtime.publishSnapshots()
            } else if (discard()) {
                runtime.fail(RecordingFailure.StartRefused)
            }
        }

    /** As a refused start, for one that something unforeseen broke off once its recording showed. */
    suspend fun settleBrokenStart(discard: suspend () -> Boolean) {
        locationFeed.stopUpdates()
        serviceBridge.stopService()
        // Only a start that carries points shows as recording before Android took the request for fixes.
        settleRefusedStart(carriesPoints = runtime.stateFlow.value.phase == RecordingPhase.RECORDING, discard)
    }

    /** Whether the service runs in the foreground now, `false` when Android refused it. */
    suspend fun startForegroundService(): Boolean = try {
        serviceBridge.ensureStarted()
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Runs to its end for a caller gone meanwhile, or the session would go on as if it were recording. */
    private suspend fun handleActivationFailure(failure: RecordingFailure, pauseJournalOnFailure: Boolean) =
        withContext(NonCancellable) {
            resetForLocationFailure()
            if (pauseJournalOnFailure) journal.pauseSafely(clock.now().toEpochMilli())
            runtime.fail(failure, endLocationUpdates = true)
        }

    private fun resetForLocationFailure() {
        autoPauseSupport.reset()
        runtime.pendingResumeFlag = true
        runtime.lastAcceptedPoint = null
        liveTrailMatcher.cancelLiveMatching(clearWindow = false)
        liveTrailMatcher.cancelPrefetches()
    }
}

/** The Stop is on disk. A transient read error needs another read, never another Stop. */
private suspend fun TrackJournal.readStoppedSession(): TrackJournalSession? = try {
    loadSession()
} catch (_: TrackJournalException.Io) {
    loadSession()
}

/** The name the hiker typed at this Stop, if any, unlike one it only offered. */
private fun FailedRecordingStop.typedName(): String? = RecordingStopName.typed(customName.orEmpty(), offeredTitle)

private suspend fun TrackJournal.pauseSafely(atEpochMillis: Long) {
    try {
        pause(atEpochMillis)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: TrackJournalException) {
        // Preserve the recorded draft on disk even if writing the pause interval fails.
    }
}
