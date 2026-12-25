package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.HikeClockUse
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingFixWindow
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingRecoverySummary
import app.openhikes.core.model.TrackJournalMetadata
import app.openhikes.core.model.TrackJournalSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Restores interrupted recording sessions from disk [TrackJournal] across app restarts and process death.
 *
 * A journal holding a session that is not yet in the hike library is never let go of here,
 * whatever failed: it is saved, brought back as the recording it was, or kept as it is on disk
 * ([KeptRecording]) to be tried again, by the next launch, the next attempt to start a recording,
 * or the hiker. Only its save or the hiker's own Discard deletes it.
 *
 * On a launch that could not open the hike library ([LibraryStorage]) the journal is all there is:
 * a recording under way comes back from it as on any launch, but claims no draft (the stand-in's
 * would be gone at the next launch) and sweeps none (the library's cannot be read). A stopped one
 * is left exactly as it is on disk and published as kept, for the first launch that can open the
 * library, which saves it here as it saves a Stop the process died during. A stopped one too short
 * to save comes back as a Stop on any launch leaves it: too short, for the hiker to discard or
 * carry on with, never kept for a save that would refuse it.
 */
@Suppress("LongParameterList")
internal class RecordingRecoverySupport(
    private val runtime: RecordingSessionRuntime,
    private val liveTrailMatcher: RecordingLiveTrailMatcher,
    private val startTownNamer: RecordingStartTownNamer,
    private val titleWords: RecordingTitleWords,
    private val clock: HikeClock,
    private val hikeRepository: HikeRepository,
    private val locationFeed: LocationFeed,
    private val motionFeed: MotionFeed,
    private val barometerFeed: BarometerFeed,
    private val journal: TrackJournal,
    private val serviceBridge: RecordingServiceBridge,
    private val hikeReminderController: HikeReminderController,
    private val libraryStorage: LibraryStorage,
    private val onParkPausedSensors: () -> Unit,
    private val locationOffPause: RecordingLocationOffPause,
    private val finalizeSession: suspend (TrackJournalSession, String?) -> Result<Hike>,
    private val summarize: suspend (TrackJournalSession, String?) -> KeptRecordingSummary
) {
    suspend fun recoverOpenSession(automaticallyResume: Boolean) {
        val current = runtime.stateFlow.value
        val canRecover = current.phase == RecordingPhase.IDLE || current.phase == RecordingPhase.RECOVERING
        if (!canRecover) return
        // Whatever the recording comes back as, it is not auto-paused, so the alarm set for that is done with.
        hikeReminderController.recordingAutoPauseDidEnd()
        runtime.stateFlow.value = current.copy(phase = RecordingPhase.RECOVERING)
        val loadedSession = try {
            journal.loadSession()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: TrackJournalException) {
            // Unreadable now is not unreadable for good (a version this one cannot read, a storage
            // error): it is kept, for the hiker to discard, never replaced by the next start.
            runtime.recoverySettled = true
            keep(KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY))
            return
        }
        val libraryDurable = libraryStorage.isDurable()
        // Whatever the journal holds now says whether a hike is kept, nothing before it.
        runtime.keptRecording = null
        val normalized = loadedSession?.let { RecordingPreparation.normalizedPoints(it.points) }
        when {
            loadedSession == null || normalized == null ->
                clearAbsentOrSettledSession(discardJournal = false, libraryDurable = libraryDurable)
            loadedSession.metadata.isSettled ->
                // Saved, intentionally discarded, or an interrupted brand-new start whose cleanup
                // did not finish: let go of it, never restore or save it again.
                clearAbsentOrSettledSession(discardJournal = true, libraryDurable = libraryDurable)
            loadedSession.metadata.endedAtEpochMillis != null &&
                !libraryDurable &&
                RecordingPreparation.hasDrawableLeg(normalized) -> {
                runtime.recoverySettled = true
                keep(
                    KeptRecording(
                        sessionId = loadedSession.metadata.sessionId,
                        summary = summarize(loadedSession, loadedSession.metadata.title),
                        waitsFor = KeptRecordingWait.LIBRARY
                    )
                )
            }
            !prepareRecoveredRuntime(loadedSession, libraryDurable) -> {
                runtime.recoverySettled = true
                keep(
                    KeptRecording(
                        sessionId = loadedSession.metadata.sessionId,
                        summary = summarize(loadedSession, loadedSession.metadata.title),
                        waitsFor = KeptRecordingWait.SAVE_RETRY
                    )
                )
            }
            else -> {
                runtime.recoverySettled = true
                runtime.stateFlow.value = runtime.stateFlow.value.copy(recoverySettled = true)
                restore(loadedSession, normalized, automaticallyResume)
            }
        }
    }

    private suspend fun clearAbsentOrSettledSession(discardJournal: Boolean, libraryDurable: Boolean) {
        if (discardJournal) runCatching { journal.discard() }
        if (libraryDurable) {
            runCatching { hikeRepository.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = null) }
        }
        runtime.recoverySettled = true
        runtime.resetSession()
    }

    private fun keep(kept: KeptRecording) {
        runtime.keptRecording = kept
        runtime.resetSession()
    }

    private suspend fun restore(
        loadedSession: TrackJournalSession,
        normalized: List<RecordingPoint>,
        automaticallyResume: Boolean
    ) {
        liveTrailMatcher.rebuildFromNormalized(normalized)
        runtime.rebuildLiveState(normalized)
        // The answer was held only by the launch that asked, so this one asks again about
        // the same first point. A walk already stopped is saved below, likely before the
        // answer is back, and is then named as one the lookup found nothing for.
        normalized.firstOrNull()?.let { first ->
            startTownNamer.nameStart(loadedSession.metadata.sessionId, first.coordinate)
        }
        if (loadedSession.metadata.endedAtEpochMillis != null) {
            // Stop wrote the name its sheet showed into the journal; a stop that showed none
            // wrote the draft's own time-of-day name, which the save may still improve on.
            runtime.lastOfferedTitle = loadedSession.metadata.title?.takeUnless { title ->
                title == RecordingTitle.defaultTitle(loadedSession.metadata.startedAtEpochMillis, titleWords)
            }
            finalizeSession(
                loadedSession.copy(points = normalized),
                loadedSession.metadata.customName
            )
        } else {
            finishActiveRecovery(loadedSession, normalized, automaticallyResume)
        }
    }

    /**
     * Makes the session's draft on a launch that can open the library, as its start would have (a
     * recording kept on a launch that could not has none yet). `false` when that fails, which
     * changes nothing: the journal is kept for the next try.
     */
    private suspend fun prepareRecoveredRuntime(session: TrackJournalSession, libraryDurable: Boolean): Boolean {
        val sessionId = session.metadata.sessionId
        val draftTitle = session.metadata.title
            ?: RecordingTitle.defaultTitle(session.metadata.startedAtEpochMillis, titleWords)
        if (libraryDurable) {
            runCatching { hikeRepository.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = HikeId(sessionId)) }
            val draftClaim = hikeRepository.createOrClaimRecordingDraft(
                hikeId = HikeId(sessionId),
                startedAtEpochMillis = session.metadata.startedAtEpochMillis,
                title = draftTitle
            )
            if (draftClaim.isFailure) return false
        } else {
            runtime.hasUnreadableDraft = true
        }
        runtime.fixWindow = RecordingFixWindow(
            session.metadata.pausedIntervals.lastOrNull()?.endedAtEpochMillis
                ?: session.metadata.startedAtEpochMillis
        )
        // The recording goes on on the clock it was on, whatever the phone's own did meanwhile.
        clock.hold(
            HikeClockUse.RECORDING,
            from = session.metadata.clockMark,
            notBeforeEpochMillis = session.lastStoredAtEpochMillis
        )
        runtime.stateFlow.value = runtime.stateFlow.value.copy(
            sessionId = sessionId,
            sessionStartedAtEpochMillis = session.metadata.startedAtEpochMillis,
            draftTitle = draftTitle
        )
        return true
    }

    private suspend fun finishActiveRecovery(
        session: TrackJournalSession,
        normalized: List<RecordingPoint>,
        automaticallyResume: Boolean
    ) {
        // One without points may never have run: it does from now on if Android takes its request for fixes.
        runtime.stateFlow.value = runtime.stateFlow.value.copy(hasRun = normalized.isNotEmpty())
        locationFeed.refreshPermissionStatus()
        val canAutoResume = automaticallyResume &&
            session.metadata.goesOnByItself(clock.now().toEpochMilli()) &&
            locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE

        if (canAutoResume) {
            // To its end though the screen that asked is gone, or it would look recorded and not be.
            withContext(NonCancellable) { tryAutoResumeRecovery(session, normalized) }
        } else {
            enterNeedsDecisionRecovery(session, normalized)
        }
    }

    private suspend fun tryAutoResumeRecovery(session: TrackJournalSession, normalized: List<RecordingPoint>) {
        val reopened = try {
            journal.reopenForAppending()
            true
        } catch (error: TrackJournalException) {
            runtime.fail(error.toStorageFailure("Recovery reopen failed"), endLocationUpdates = false)
            false
        }
        if (!reopened) return

        val recoveredAtMillis = clock.now().toEpochMilli()
        runtime.fixWindow = RecordingFixWindow(recoveredAtMillis)
        runtime.lastAcceptedPoint = null
        runtime.pendingResumeFlag = normalized.isNotEmpty()
        val phase = if (normalized.isEmpty()) RecordingPhase.WAITING_FOR_FIX else RecordingPhase.RECORDING
        runtime.stateFlow.value = runtime.stateFlow.value.copy(phase = phase)
        val profile = runtime.computeEnergyProfile(isAutoPaused = false)
        if (tryEnsureServiceStarted()) {
            val registrationFailure = locationFeed.startUpdates(profile).toRecordingFailure()
            if (registrationFailure == null) {
                runtime.publishEnergyProfile(profile)
                val carriedElevation = normalized.lastOrNull { it.elevationMeters != null }?.elevationMeters
                runtime.elevationFilter.restart(elevationMeters = carriedElevation)
                locationOffPause.startSensorsOrBegin(recoveredAtMillis)
                val started = runtime.stateFlow.value
                if (started.isRunning) {
                    runtime.stateFlow.value = started.copy(recoveryState = RecordingRecoveryState.Resumed)
                }
                runtime.publishSnapshots()
            } else {
                failRecoveryRegistration(registrationFailure, recoveredAtMillis)
            }
        } else {
            locationFeed.stopUpdates()
            motionFeed.stop()
            barometerFeed.stop()
            pauseJournalIgnoringErrors(recoveredAtMillis)
            runtime.pendingResumeFlag = false
            runtime.lastAcceptedPoint = normalized.lastOrNull()
            enterNeedsDecisionRecovery(session, normalized, serviceAlreadyRefused = true)
        }
    }

    private suspend fun failRecoveryRegistration(failure: RecordingFailure, recoveredAtMillis: Long) {
        locationFeed.stopUpdates()
        motionFeed.stop()
        barometerFeed.stop()
        pauseJournalIgnoringErrors(recoveredAtMillis)
        runtime.stateFlow.value = runtime.stateFlow.value.copy(
            recoveryState = RecordingRecoveryState.Absent
        )
        runtime.fail(failure, endLocationUpdates = true)
    }

    private suspend fun pauseJournalIgnoringErrors(atEpochMillis: Long) {
        try {
            journal.pause(atEpochMillis)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: TrackJournalException) {
            // Keep the recovered session on disk even if writing the pause interval fails.
        }
    }

    private suspend fun enterNeedsDecisionRecovery(
        session: TrackJournalSession,
        normalized: List<RecordingPoint>,
        serviceAlreadyRefused: Boolean = false
    ) {
        val summary = RecordingRecoverySummary(
            startedAtEpochMillis = session.metadata.startedAtEpochMillis,
            lastUpdatedAtEpochMillis = session.metadata.lastUpdatedAtEpochMillis,
            distanceMeters = runtime.accumulator.distanceMeters,
            pointCount = normalized.size
        )
        runtime.stateFlow.value = runtime.stateFlow.value.copy(
            phase = RecordingPhase.PAUSED,
            recoveryState = RecordingRecoveryState.NeedsDecision(summary)
        )
        runtime.hasParkedPausedSensors = false
        runtime.publishSnapshots()
        val hasFineLocation = locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE
        if (hasFineLocation && !serviceAlreadyRefused) {
            hikeReminderController.recordingDidPause(
                anchor = normalized.lastOrNull()?.coordinate,
                pausedAtEpochMillis = clock.now().toEpochMilli()
            )
            if (hikeReminderController.isWatchingPausedRecording && !tryEnsureServiceStarted()) {
                hikeReminderController.recordingCannotBeWatched()
            }
        }
        onParkPausedSensors()
    }

    /** Only Android’s two refusals mean pause. Other errors must reach [RecordingStarts]. */
    private suspend fun tryEnsureServiceStarted(): Boolean = try {
        serviceBridge.ensureStarted()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

/**
 * Whether a recording whose process ended goes on without asking the hiker: it was running, not
 * paused, and what it last wrote is no older than a break they would not have noticed.
 */
internal fun TrackJournalMetadata.goesOnByItself(nowEpochMillis: Long): Boolean =
    !isPaused && nowEpochMillis - lastUpdatedAtEpochMillis < RECENT_RECOVERY_WINDOW_MILLIS

private const val RECENT_RECOVERY_WINDOW_MILLIS = 300_000L
