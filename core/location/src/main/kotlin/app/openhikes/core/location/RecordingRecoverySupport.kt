package app.openhikes.core.location

import app.openhikes.core.common.OpenHikesClock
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
import app.openhikes.core.model.TrackJournalSession
import kotlinx.coroutines.CancellationException

/**
 * Restores interrupted recording sessions from disk [TrackJournal] across app restarts and process death.
 *
 * On a launch that could not open the hike library ([LibraryStorage]) the journal is all there is:
 * a recording under way comes back from it as on any launch, but claims no draft (the stand-in's
 * would be gone at the next launch) and sweeps none (the library's cannot be read). A stopped one
 * is left exactly as it is on disk and published as [KeptRecording], for the first launch that can
 * open the library, which saves it here as it saves a Stop the process died during.
 */
@Suppress("LongParameterList")
internal class RecordingRecoverySupport(
    private val runtime: RecordingSessionRuntime,
    private val liveTrailMatcher: RecordingLiveTrailMatcher,
    private val startTownNamer: RecordingStartTownNamer,
    private val titleWords: RecordingTitleWords,
    private val clock: OpenHikesClock,
    private val hikeRepository: HikeRepository,
    private val locationFeed: LocationFeed,
    private val motionFeed: MotionFeed,
    private val barometerFeed: BarometerFeed,
    private val journal: TrackJournal,
    private val serviceBridge: RecordingServiceBridge,
    private val hikeReminderController: HikeReminderController,
    private val libraryStorage: LibraryStorage,
    private val onParkPausedSensors: () -> Unit,
    private val finalizeSession: suspend (TrackJournalSession, String?) -> Result<Hike>
) {
    suspend fun recoverOpenSession(automaticallyResume: Boolean) {
        val current = runtime.stateFlow.value
        val canRecover = current.phase == RecordingPhase.IDLE || current.phase == RecordingPhase.RECOVERING
        if (canRecover) {
            runtime.stateFlow.value = current.copy(phase = RecordingPhase.RECOVERING)
            val loadedSession = runCatching { journal.loadSession() }.getOrElse { error ->
                runtime.fail(
                    RecordingFailure.Storage(error.message ?: "Recovery failed"),
                    endLocationUpdates = false
                )
                return
            }
            val libraryDurable = libraryStorage.isDurable()
            // Whatever the journal holds now says whether a recording is kept, nothing before it.
            runtime.keptRecording = null
            if (loadedSession == null) {
                if (libraryDurable) {
                    runCatching { hikeRepository.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = null) }
                }
                runtime.resetSession()
            } else if (loadedSession.metadata.endedAtEpochMillis != null && !libraryDurable) {
                runtime.keptRecording = KeptRecording(loadedSession.metadata.sessionId)
                runtime.resetSession()
            } else if (prepareRecoveredRuntime(loadedSession, libraryDurable)) {
                val normalized = RecordingPreparation.normalizedPoints(loadedSession.points)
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
        }
    }

    private suspend fun prepareRecoveredRuntime(session: TrackJournalSession, libraryDurable: Boolean): Boolean {
        val sessionId = session.metadata.sessionId
        val draftTitle = session.metadata.title
            ?: RecordingTitle.defaultTitle(session.metadata.startedAtEpochMillis, titleWords)
        if (libraryDurable) {
            runCatching { hikeRepository.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = HikeId(sessionId)) }
            // A recording kept on a launch that could not open the library has no draft yet: this
            // makes it, as its start would have.
            val draftClaim = hikeRepository.createOrClaimRecordingDraft(
                hikeId = HikeId(sessionId),
                startedAtEpochMillis = session.metadata.startedAtEpochMillis,
                title = draftTitle
            )
            if (draftClaim.isFailure) {
                runtime.fail(
                    RecordingFailure.Save(draftClaim.exceptionOrNull()?.message ?: "Draft recovery failed"),
                    endLocationUpdates = false
                )
                return false
            }
        } else {
            runtime.hasUnreadableDraft = true
        }
        runtime.fixWindow = RecordingFixWindow(
            session.metadata.pausedIntervals.lastOrNull()?.endedAtEpochMillis
                ?: session.metadata.startedAtEpochMillis
        )
        runtime.sessionMonotonicBaseMillis = null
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
        val wasPaused = session.metadata.pausedIntervals.lastOrNull()?.endedAtEpochMillis == null &&
            session.metadata.pausedIntervals.isNotEmpty()
        val isRecent = (clock.now().toEpochMilli() - session.metadata.lastUpdatedAtEpochMillis) <
            RECENT_RECOVERY_WINDOW_MILLIS
        locationFeed.refreshPermissionStatus()
        val canAutoResume = !wasPaused &&
            automaticallyResume &&
            isRecent &&
            locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE

        if (canAutoResume) {
            tryAutoResumeRecovery(session, normalized)
        } else {
            enterNeedsDecisionRecovery(session, normalized)
        }
    }

    private suspend fun tryAutoResumeRecovery(session: TrackJournalSession, normalized: List<RecordingPoint>) {
        val reopened = try {
            journal.reopenForAppending()
            true
        } catch (error: TrackJournalException) {
            runtime.fail(
                RecordingFailure.Storage(error.message ?: "Recovery reopen failed"),
                endLocationUpdates = false
            )
            false
        }
        if (!reopened) return

        val recoveredAtMillis = clock.now().toEpochMilli()
        runtime.fixWindow = RecordingFixWindow(recoveredAtMillis)
        runtime.lastAcceptedPoint = null
        runtime.pendingResumeFlag = normalized.isNotEmpty()
        val phase = if (normalized.isEmpty()) RecordingPhase.WAITING_FOR_FIX else RecordingPhase.RECORDING
        runtime.stateFlow.value = runtime.stateFlow.value.copy(
            phase = phase,
            recoveryState = RecordingRecoveryState.Resumed
        )
        val profile = runtime.applyEnergyProfile(isAutoPaused = false)
        if (tryEnsureServiceStarted()) {
            val carriedElevation = normalized.lastOrNull { it.elevationMeters != null }?.elevationMeters
            runtime.elevationFilter.restart(elevationMeters = carriedElevation)
            motionFeed.start()
            barometerFeed.start()
            locationFeed.startUpdates(profile)
            runtime.publishSnapshots()
        } else {
            locationFeed.stopUpdates()
            motionFeed.stop()
            barometerFeed.stop()
            try {
                journal.pause(recoveredAtMillis)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: TrackJournalException) {
                // Surface recovered draft as NeedsDecision even if pause metadata write fails.
            }
            runtime.pendingResumeFlag = false
            runtime.lastAcceptedPoint = normalized.lastOrNull()
            enterNeedsDecisionRecovery(session, normalized, serviceAlreadyRefused = true)
        }
    }

    private fun enterNeedsDecisionRecovery(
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
                hikeReminderController.recordingDidEnd()
            }
        }
        onParkPausedSensors()
    }

    private fun tryEnsureServiceStarted(): Boolean = try {
        serviceBridge.ensureStarted()
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private companion object {
        const val RECENT_RECOVERY_WINDOW_MILLIS = 300_000L
    }
}
