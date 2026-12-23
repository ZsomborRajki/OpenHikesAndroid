package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RecordingStartTownSource
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.SettledRecordingStop
import app.openhikes.core.model.TrailGraphProvider
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Production [RecordingController] coordinating live location ingestion, crash-safe [TrackJournal]
 * writes, auto-pause, energy throttling, draft persistence, and Live Update notifications.
 *
 * ## A launch that could not open the hike library
 *
 * On such a launch ([LibraryStorage]) the library is an empty stand-in that lasts as long as the
 * process, so nothing of a recording goes into it: a hike saved there, or a draft made there, would
 * be gone at the next launch, and a save deletes the journal that was the hike's only other copy.
 * The [TrackJournal] carries the recording alone instead, as it carries every recording through a
 * crash: start, pause, resume and a relaunch work as on any launch, with no draft.
 *
 * Stop writes the end, the pauses and the name into the journal as it always does, prepares the
 * hike as a save would (a recording too short to save fails the same way), and then keeps the
 * journal rather than saving it: the hiker is told it is kept ([KeptRecording]), [stop] answers
 * [RecordingKeptException], and no hike id exists for any surface to open or show as saved. Every
 * surface that stops a recording (the app's screens, the Quick Settings tile, the watch) goes
 * through this engine and says so in its own words.
 *
 * A hike can still be recorded, one at a time: Stop keeps it on the device rather than saving it,
 * no new recording starts until it is saved or the hiker discards it, and the first launch that
 * opens the library saves it once, as the Stop that kept it would have, before anything can start
 * a recording and without the rating prompt.
 *
 * That save is the interrupted-recording recovery ([recoverOpenSession]), which runs at launch and
 * before every start, and saves the kept journal as it saves a Stop the process died during: the
 * same hike, walk, Health Connect filing and History entry. The one thing that does not carry over
 * is what the recording held only in memory: the step counts it read are gone with the process, as
 * after any crash, so the save tells two paths across a gap apart without them.
 *
 * A stopped hike's journal is left byte for byte as it is by every later launch that cannot open
 * the library (a recording still under way is resumed and appended to, as on any launch), and by
 * every recovery that cannot save it, which keeps it ([KeptRecordingWait.SAVE_RETRY]) to be tried
 * again at the next launch, the next start and the hiker's Try again. Nothing but its save or the
 * hiker's own Discard ([discardKeptRecording]) overwrites or deletes it. Sharing it
 * ([exportKeptRecording]) reads it and changes nothing.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
internal class DefaultRecordingController @Inject constructor(
    private val clock: HikeClock,
    private val locationFeed: LocationFeed,
    motionFeed: MotionFeed,
    barometerFeed: BarometerFeed,
    distanceEvidenceSource: RecordingDistanceEvidenceSource,
    trailGraphProvider: TrailGraphProvider,
    powerMonitor: DevicePowerMonitor,
    userSettingsRepository: UserSettingsRepository,
    hikeRepository: HikeRepository,
    private val journal: TrackJournal,
    notificationController: LiveUpdateNotificationController,
    serviceBridge: RecordingServiceBridge,
    private val hikeReminderController: HikeReminderController,
    launchConfigHolder: LaunchConfigHolder,
    titleWords: RecordingTitleWords,
    startTownSource: RecordingStartTownSource,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) : RecordingController {
    private val engineMutex = Mutex()
    private val engineContext = applicationScope.coroutineContext.minusKey(Job)
    private val journalQueue = SerialTaskQueue(applicationScope)
    private val startedMotionFeed = StartedMotionFeed(motionFeed)
    private val takenLocationFeed = RecordingLocationFeed(locationFeed)
    private val takenService = RecordingService(serviceBridge)
    private val runtime = RecordingSessionRuntime(
        clock = clock,
        locationFeed = takenLocationFeed,
        motionFeed = startedMotionFeed,
        barometerFeed = barometerFeed,
        notificationController = notificationController,
        serviceBridge = takenService
    )
    private val liveTrailMatcher = RecordingLiveTrailMatcher(
        runtime = runtime,
        engineMutex = engineMutex,
        trailGraphProvider = trailGraphProvider,
        distanceEvidenceSource = distanceEvidenceSource,
        scope = applicationScope,
        defaultDispatcher = defaultDispatcher,
        titleWords = titleWords
    )
    private val startTownNamer = RecordingStartTownNamer(source = startTownSource, scope = applicationScope)
    private val autoPauseSupport: RecordingAutoPauseSupport = RecordingAutoPauseSupport(
        runtime = runtime,
        engineMutex = engineMutex,
        clock = clock,
        journal = journal,
        journalQueue = journalQueue,
        userSettingsRepository = userSettingsRepository,
        launchConfigHolder = launchConfigHolder,
        hikeReminderController = hikeReminderController,
        motionFeed = startedMotionFeed,
        scope = applicationScope,
        onReplayFix = { fix, receivedAt -> lifecycleSupport.acceptFix(fix, receivedAt) },
        onParkPausedSensors = { lifecycleSupport.parkPausedSensors() },
        onApplyEnergyProfile = { isAutoPaused, pauseJournalOnFailure ->
            lifecycleSupport.applyEnergyProfileChange(
                isAutoPaused = isAutoPaused,
                pauseJournalOnFailure = pauseJournalOnFailure
            )
        },
        onLiveRebuilt = { points -> liveTrailMatcher.rebuildFromNormalized(points) }
    )
    private val locationOffPause = RecordingLocationOffPause(
        runtime = runtime,
        autoPauseSupport = autoPauseSupport,
        liveTrailMatcher = liveTrailMatcher,
        hikeReminderController = hikeReminderController,
        locationFeed = takenLocationFeed,
        motionFeed = startedMotionFeed,
        barometerFeed = barometerFeed,
        journal = journal,
        journalQueue = journalQueue
    )
    private val lifecycleSupport: RecordingLifecycleSupport = RecordingLifecycleSupport(
        runtime = runtime,
        autoPauseSupport = autoPauseSupport,
        liveTrailMatcher = liveTrailMatcher,
        locationOffPause = locationOffPause,
        startTownNamer = startTownNamer,
        titleWords = titleWords,
        clock = clock,
        hikeRepository = hikeRepository,
        locationFeed = takenLocationFeed,
        motionFeed = startedMotionFeed,
        barometerFeed = barometerFeed,
        journal = journal,
        journalQueue = journalQueue,
        serviceBridge = takenService,
        hikeReminderController = hikeReminderController,
        defaultDispatcher = defaultDispatcher,
        libraryStorage = libraryStorage,
        keepUntilLibraryOpens = { pending -> keptSupport.keepUntilLibraryOpens(pending) }
    )
    private val keptSupport: KeptRecordingSupport = KeptRecordingSupport(
        runtime = runtime,
        journal = journal,
        hikeRepository = hikeRepository,
        libraryStorage = libraryStorage,
        titleWords = titleWords,
        defaultDispatcher = defaultDispatcher,
        prepareSave = { session, customName, offeredTitle ->
            lifecycleSupport.prepareSave(session, customName, offeredTitle)
        }
    )
    private val recoverySupport: RecordingRecoverySupport = RecordingRecoverySupport(
        runtime = runtime,
        liveTrailMatcher = liveTrailMatcher,
        startTownNamer = startTownNamer,
        titleWords = titleWords,
        clock = clock,
        hikeRepository = hikeRepository,
        locationFeed = takenLocationFeed,
        motionFeed = startedMotionFeed,
        barometerFeed = barometerFeed,
        journal = journal,
        serviceBridge = takenService,
        hikeReminderController = hikeReminderController,
        libraryStorage = libraryStorage,
        onParkPausedSensors = { lifecycleSupport.parkPausedSensors() },
        locationOffPause = locationOffPause,
        finalizeSession = { session, customName -> lifecycleSupport.finishPreparedSession(session, customName) },
        summarize = { session, title -> keptSupport.summary(session, title) }
    )

    private val locationOffWatch = LocationOffWatch(
        locationFeed = locationFeed,
        clock = clock,
        onWentOff = { since -> engineMutex.withLock { locationOffPause.begin(since) } },
        onCameBack = { engineMutex.withLock { lifecycleSupport.locationCameBack() } }
    )

    override val state: StateFlow<RecordingSessionState> = runtime.stateFlow
    override val stats: StateFlow<RecordingStatsSnapshot> = runtime.statsFlow
    override val trace: StateFlow<RecordingTraceSnapshot> = runtime.traceFlow
    override val completedSave: StateFlow<CompletedRecordingSave?> = runtime.completedSaveFlow.asStateFlow()

    init {
        runtime.displayedTraceProvider = { hikeId, tintHex ->
            liveTrailMatcher.displayedTraceSnapshot(hikeId = hikeId, tintHex = tintHex)
        }
        runtime.onReset = {
            liveTrailMatcher.reset()
            startTownNamer.forget()
        }
        runtime.onRecordingEnded = { hikeReminderController.recordingDidEnd() }
        runtime.onRecordingFailed = { hikeReminderController.recordingCannotBeWatched() }
        hikeReminderController.hasActiveRecording = { runtime.stateFlow.value.isActive }
        hikeReminderController.activeRecordingId = { runtime.stateFlow.value.sessionId }
        hikeReminderController.onPausedRecordingWatchEnded = {
            applicationScope.launch {
                engineMutex.withLock {
                    lifecycleSupport.stopWatchingPausedRecording()
                }
            }
        }
        applicationScope.launch {
            locationFeed.fixes.collect { fix ->
                engineMutex.withLock {
                    lifecycleSupport.acceptFix(clock.placed(fix), clock.now().toEpochMilli())
                }
            }
        }
        applicationScope.launch { locationOffWatch.run() }
        applicationScope.launch {
            startedMotionFeed.motionState.collect { motion ->
                engineMutex.withLock {
                    runtime.latestMotionState = motion
                    autoPauseSupport.motionChanged()
                }
            }
        }
        applicationScope.launch {
            // Steps count only while recording with the recording's sensors started, which waits for
            // its foreground service: a pause or Auto-Pause ends the counter's run, and a new or
            // ended session forgets the last one's readings.
            combine(runtime.stateFlow, startedMotionFeed.isStarted) { state, sensorsStarted ->
                val capturing = state.phase == RecordingPhase.WAITING_FOR_FIX ||
                    state.phase == RecordingPhase.RECORDING
                state.sessionId to (capturing && !state.isAutoPaused && sensorsStarted)
            }
                .distinctUntilChanged()
                .collect { (sessionId, collecting) -> distanceEvidenceSource.track(sessionId, collecting) }
        }
        applicationScope.launch {
            barometerFeed.relativeAltitudeMeters.collect { relativeMeters ->
                if (relativeMeters != null) {
                    engineMutex.withLock {
                        runtime.elevationFilter.update(relativeMeters)
                    }
                }
            }
        }
        applicationScope.launch {
            powerMonitor.powerState.collect { power ->
                engineMutex.withLock {
                    runtime.lastPowerState = power
                    if (runtime.stateFlow.value.isActive) {
                        val isAutoPaused = autoPauseSupport.isAutoPaused
                        lifecycleSupport.applyEnergyProfileChange(
                            isAutoPaused = isAutoPaused,
                            pauseJournalOnFailure = !isAutoPaused
                        )
                    }
                }
            }
        }
        applicationScope.launch {
            userSettingsRepository.userSettings.collect { settings ->
                notificationController.onPreferencesChanged(
                    liveUpdatesEnabled = settings.liveUpdatesEnabled,
                    distanceUnit = settings.distanceUnit
                )
            }
        }
        applicationScope.launch {
            journal.backgroundFlushFailures.collect { failure ->
                engineMutex.withLock {
                    val current = runtime.stateFlow.value
                    if (
                        current.isActive &&
                        current.phase != RecordingPhase.FAILED &&
                        journal.isUnresolved(failure)
                    ) {
                        runtime.fail(failure.error.toStorageFailure("Journal flush failed"))
                    }
                }
            }
        }
    }

    override fun elapsedSeconds(): Double = runtime.elapsedSeconds()

    override fun photoCoordinateAt(shutterEpochMillis: Long?): GeoCoordinate? =
        runtime.photoCoordinateAt(shutterEpochMillis)

    override fun consumeCompletedSave(hikeId: HikeId) {
        if (runtime.completedSaveFlow.value?.hikeId == hikeId) {
            runtime.completedSaveFlow.value = null
        }
    }

    override val unclaimedSeed: RecordingSeed?
        get() = runtime.unclaimedSeed

    override fun letGoOfUnclaimedWalk() {
        applicationScope.launch {
            engineMutex.withLock { runtime.unclaimedSeed = null }
        }
    }

    override suspend fun start() = start(carrying = null)

    /**
     * In the application scope, as [stop] is: a hiker who goes straight Back closes the screen that
     * asked, and a start cut off halfway would leave them walking on unrecorded, with an open, empty
     * session in the journal for the next start to go on with.
     */
    override suspend fun start(carrying: RecordingSeed?) {
        applicationScope.async {
            engineMutex.withLock {
                val current = runtime.stateFlow.value
                if (current.phase == RecordingPhase.FAILED && current.sessionId == null) {
                    runtime.resetSession()
                }
                settleJournalBeforeStartLocked()
                if (!canStartLocked()) return@withLock
                runtime.completedSaveFlow.value = null
                runtime.takeSeedForStart(carrying)
                runtime.startRequested = true
                lifecycleSupport.activateSessionIfPossible()
            }
        }.await()
    }

    override suspend fun onPermissionResult(grantedFine: Boolean) = onPermissionResult(grantedFine, carrying = null)

    /** In the application scope, for the same reason as [start]. */
    override suspend fun onPermissionResult(grantedFine: Boolean, carrying: RecordingSeed?) {
        applicationScope.async {
            engineMutex.withLock {
                locationFeed.refreshPermissionStatus()
                val current = runtime.stateFlow.value
                if (grantedFine && locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE) {
                    if (current.phase == RecordingPhase.FAILED && current.sessionId == null) {
                        runtime.resetSession()
                    }
                    settleJournalBeforeStartLocked()
                    if (canStartLocked()) {
                        runtime.completedSaveFlow.value = null
                        runtime.takeSeedForStart(carrying)
                        runtime.startRequested = true
                        lifecycleSupport.activateSessionIfPossible()
                    }
                } else if (
                    current.sessionId == null ||
                    runtime.startRequested ||
                    current.phase == RecordingPhase.WAITING_FOR_FIX
                ) {
                    val failure = if (locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_COARSE) {
                        RecordingFailure.PreciseLocationRequired
                    } else {
                        RecordingFailure.LocationDenied
                    }
                    // The refused start's seed stays for the recording screen's retry.
                    if (current.sessionId == null) runtime.takeSeedForStart(carrying)
                    runtime.fail(failure, endLocationUpdates = current.sessionId != null)
                }
            }
        }.await()
    }

    override suspend fun pause(expectedSessionId: String?) = withContext(engineContext) {
        engineMutex.withLock {
            if (expectedSessionId != null && runtime.stateFlow.value.sessionId != expectedSessionId) return@withLock
            lifecycleSupport.pause()
        }
    }

    /**
     * Carried through once asked for, though whoever asked is gone: a screen closed meanwhile, or
     * the service a notification's Resume came to, which stops when Android refuses it the foreground.
     */
    override suspend fun resume(expectedSessionId: String?): RecordingFailure? =
        withContext(engineContext + NonCancellable) {
            engineMutex.withLock {
                val sessionId = runtime.stateFlow.value.sessionId
                if (expectedSessionId != null && sessionId != expectedSessionId) return@withLock null
                lifecycleSupport.resume()
                // Read before the next Resume can clear it.
                runtime.stateFlow.value.failure
            }
        }

    override suspend fun settledStopDecision(expectedSessionId: String?): SettledRecordingStop? =
        withContext(engineContext) {
            engineMutex.withLock {
                lifecycleSupport.settledStopDecision(expectedSessionId)
            }
        }

    override suspend fun suggestedTitle(): String = withContext(engineContext) {
        val snapshot = engineMutex.withLock {
            liveTrailMatcher.captureTitleSnapshot(
                startedAtEpochMillis = runtime.stateFlow.value.sessionStartedAtEpochMillis
                    ?: clock.now().toEpochMilli(),
                town = startTownNamer.town(runtime.stateFlow.value.sessionId),
                distanceMeters = runtime.accumulator.distanceMeters,
                route = runtime.tracePoints
            )
        }
        snapshot.buildTitle()
    }

    override suspend fun suggestedTitleForSession(expectedSessionId: String): String? = withContext(engineContext) {
        val snapshot = engineMutex.withLock {
            val current = runtime.stateFlow.value
            if (!current.isStoppable || current.sessionId != expectedSessionId) {
                null
            } else {
                liveTrailMatcher.captureTitleSnapshot(
                    startedAtEpochMillis = current.sessionStartedAtEpochMillis ?: clock.now().toEpochMilli(),
                    town = startTownNamer.town(expectedSessionId),
                    distanceMeters = runtime.accumulator.distanceMeters,
                    route = runtime.tracePoints
                )
            }
        }
        snapshot?.buildTitle()
    }

    override suspend fun stop(customName: String?, offeredTitle: String?, expectedSessionId: String?): Result<Hike> =
        applicationScope.async {
            engineMutex.withLock {
                lifecycleSupport.stop(customName, offeredTitle, expectedSessionId)
            }
        }.await()

    override suspend fun retrySave(): Result<Hike> = applicationScope.async {
        engineMutex.withLock {
            lifecycleSupport.retrySave()
        }
    }.await()

    override suspend fun discard() {
        applicationScope.async {
            engineMutex.withLock {
                lifecycleSupport.discard()
            }
        }.await()
    }

    override suspend fun discardSession(expectedSessionId: String): Boolean = applicationScope.async {
        engineMutex.withLock {
            runtime.stateFlow.value.sessionId == expectedSessionId && lifecycleSupport.discard()
        }
    }.await()

    override suspend fun discardSessionIfEmpty(expectedSessionId: String): EmptySessionDiscardResult =
        applicationScope.async {
            engineMutex.withLock {
                val decision = lifecycleSupport.settledStopDecision(expectedSessionId)
                when {
                    decision == null -> EmptySessionDiscardResult.StaleOrBusy
                    decision.step != RecordingStopStep.END_EMPTY -> EmptySessionDiscardResult.NotEmpty(decision.step)
                    else -> if (lifecycleSupport.discard()) {
                        EmptySessionDiscardResult.Discarded
                    } else {
                        EmptySessionDiscardResult.CleanupFailed
                    }
                }
            }
        }.await()

    override fun dismissFailure() {
        val current = runtime.stateFlow.value
        if ((current.phase != RecordingPhase.FAILED && !current.isResumeRefused) || current.canRetrySave) return
        // A discard the hiker confirmed waits to be finished, never to carry on as a recording.
        if (current.failure is RecordingFailure.Discard && current.sessionId != null) return
        if (current.sessionId == null) {
            runtime.resetSession()
        } else {
            runtime.stateFlow.value = current.copy(phase = RecordingPhase.PAUSED, failure = null)
        }
    }

    override fun dismissRecoveryNotice() {
        val current = runtime.stateFlow.value
        if (current.recoveryState == RecordingRecoveryState.Resumed) {
            runtime.stateFlow.value = current.copy(recoveryState = RecordingRecoveryState.Absent)
        }
    }

    override suspend fun hasUnsettledRecording(): Boolean = state.value.isActive || journal.holdsUnsavedSession()

    /**
     * Once settled, asking again changes nothing, as every tap on the tile or a reminder does, but
     * only with the journal proven empty: a recording saved or discarded whose files are still on
     * disk is one whose deletion failed, and is deleted now.
     *
     * Carried through though whoever asked is gone, a screen closed or rotated meanwhile: cut off
     * halfway it would stay [RecordingPhase.RECOVERING], which everyone else waits out.
     */
    override suspend fun recoverOpenSession(automaticallyResume: Boolean) =
        withContext(engineContext + NonCancellable) {
            engineMutex.withLock {
                publishLibraryStorageLocked()
                val current = runtime.stateFlow.value
                val isIdle = current.phase == RecordingPhase.IDLE && current.keptRecording == null
                if (!runtime.recoverySettled || !isIdle || journal.hasSession()) {
                    recoverySupport.recoverOpenSession(automaticallyResume)
                }
            }
        }

    override suspend fun unrecoveredSessionId(): String? = withContext(engineContext) {
        engineMutex.withLock {
            val current = runtime.stateFlow.value
            val awaitsRecovery = !runtime.recoverySettled &&
                current.phase == RecordingPhase.IDLE &&
                current.sessionId == null
            if (awaitsRecovery) journal.openSession()?.sessionId else null
        }
    }

    override suspend fun exportKeptRecording(): Result<ExportedGpx> = withContext(engineContext) {
        engineMutex.withLock {
            val current = runtime.stateFlow.value
            val kept = current.keptRecording
            if (kept == null || current.phase != RecordingPhase.IDLE) {
                Result.failure(IllegalStateException("No kept recording to share"))
            } else {
                keptSupport.export(kept)
            }
        }
    }

    override suspend fun discardKeptRecording(expectedSessionId: String?): Boolean = applicationScope.async {
        engineMutex.withLock {
            val current = runtime.stateFlow.value
            val kept = current.keptRecording
            kept != null &&
                kept.sessionId == expectedSessionId &&
                current.phase == RecordingPhase.IDLE &&
                keptSupport.discard(kept)
        }
    }.await()

    /**
     * A journal on disk holding a session not yet in the library is a hike no start may replace:
     * one under way when the process ended, one stopped and kept, or one whose save failed. Each
     * start brings it back first, as [recoverOpenSession] does at launch, so the save is tried again
     * there: saved, the start goes on; brought back or kept, it does not ([canStartLocked]).
     */
    private suspend fun settleJournalBeforeStartLocked() {
        publishLibraryStorageLocked()
        val current = runtime.stateFlow.value
        val idle = current.phase == RecordingPhase.IDLE && current.sessionId == null
        if (idle && journal.holdsUnsavedSession()) {
            recoverySupport.recoverOpenSession(automaticallyResume = true)
        }
    }

    /** Idle, with no unsaved hike waiting in the journal a new recording would replace. */
    private fun canStartLocked(): Boolean {
        val current = runtime.stateFlow.value
        return current.phase == RecordingPhase.IDLE && current.keptRecording == null
    }

    private suspend fun publishLibraryStorageLocked() {
        val unavailable = !libraryStorage.isDurable()
        if (runtime.libraryUnavailable != unavailable || runtime.stateFlow.value.libraryUnavailable != unavailable) {
            runtime.libraryUnavailable = unavailable
            runtime.stateFlow.value = runtime.stateFlow.value.copy(libraryUnavailable = unavailable)
        }
    }

    override suspend fun flushJournal() {
        applicationScope.async {
            engineMutex.withLock {
                val current = runtime.stateFlow.value
                if (!current.isActive || current.phase == RecordingPhase.FAILED) return@withLock
                journalQueue.drain()
                try {
                    journal.flush()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: TrackJournalException) {
                    if (!journal.hasPendingRetry()) {
                        runtime.fail(error.toStorageFailure("Journal flush failed"))
                    }
                }
                runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
            }
        }.await()
    }
}
