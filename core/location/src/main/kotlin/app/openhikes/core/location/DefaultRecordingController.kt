package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.EmptySessionDiscardResult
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
 * On a launch whose hike library could not be opened ([LibraryStorage]), the engine neither starts
 * nor recovers a recording. A save goes into the library and then deletes the journal, so a hike
 * saved into the temporary stand-in would be gone at the end of the launch along with the journal
 * that was its only copy. Every surface that starts or stops a recording (the app, the Quick
 * Settings tile and its hand-off, a launcher shortcut, the watch) goes through this engine, so none
 * can: a start fails with [RecordingFailure.LibraryUnavailable], which the recording screen shows,
 * and the journal of a recording under way stays on disk, untouched, for the next launch whose
 * library is durable to recover and save.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
internal class DefaultRecordingController @Inject constructor(
    private val clock: OpenHikesClock,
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
    private val runtime = RecordingSessionRuntime(
        clock = clock,
        locationFeed = locationFeed,
        motionFeed = startedMotionFeed,
        barometerFeed = barometerFeed,
        notificationController = notificationController,
        serviceBridge = serviceBridge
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
        onLiveRebuilt = { points -> liveTrailMatcher.rebuildFromNormalized(points) }
    )
    private val lifecycleSupport: RecordingLifecycleSupport = RecordingLifecycleSupport(
        runtime = runtime,
        autoPauseSupport = autoPauseSupport,
        liveTrailMatcher = liveTrailMatcher,
        startTownNamer = startTownNamer,
        titleWords = titleWords,
        clock = clock,
        hikeRepository = hikeRepository,
        locationFeed = locationFeed,
        motionFeed = startedMotionFeed,
        barometerFeed = barometerFeed,
        journal = journal,
        journalQueue = journalQueue,
        serviceBridge = serviceBridge,
        hikeReminderController = hikeReminderController,
        defaultDispatcher = defaultDispatcher,
        libraryStorage = libraryStorage
    )
    private val recoverySupport: RecordingRecoverySupport = RecordingRecoverySupport(
        runtime = runtime,
        liveTrailMatcher = liveTrailMatcher,
        startTownNamer = startTownNamer,
        titleWords = titleWords,
        clock = clock,
        hikeRepository = hikeRepository,
        locationFeed = locationFeed,
        motionFeed = startedMotionFeed,
        barometerFeed = barometerFeed,
        journal = journal,
        serviceBridge = serviceBridge,
        hikeReminderController = hikeReminderController,
        onParkPausedSensors = { lifecycleSupport.parkPausedSensors() },
        finalizeSession = { session, customName -> lifecycleSupport.finishPreparedSession(session, customName) }
    )

    override val state: StateFlow<RecordingSessionState> = runtime.stateFlow
    override val stats: StateFlow<RecordingStatsSnapshot> = runtime.statsFlow
    override val trace: StateFlow<RecordingTraceSnapshot> = runtime.traceFlow
    override val completedSave: StateFlow<CompletedRecordingSave?> = runtime.completedSaveFlow.asStateFlow()

    init {
        runtime.displayedRouteProvider = { liveTrailMatcher.displayedRoute(runtime.tracePoints) }
        runtime.onReset = {
            liveTrailMatcher.reset()
            startTownNamer.forget()
        }
        runtime.onRecordingEnded = { hikeReminderController.recordingDidEnd() }
        hikeReminderController.hasActiveRecording = { runtime.stateFlow.value.isActive }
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
                    lifecycleSupport.acceptFix(fix, clock.now().toEpochMilli())
                }
            }
        }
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
                        runtime.applyEnergyProfile(autoPauseSupport.isAutoPaused)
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
            journal.backgroundFlushFailures.collect { error ->
                engineMutex.withLock {
                    if (runtime.stateFlow.value.isActive) {
                        runtime.fail(RecordingFailure.Storage(error.message ?: "Journal flush failed"))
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

    override suspend fun start(carrying: RecordingSeed?) = withContext(engineContext) {
        engineMutex.withLock {
            val current = runtime.stateFlow.value
            if (current.phase == RecordingPhase.FAILED && current.sessionId == null) {
                runtime.resetSession()
            }
            if (runtime.stateFlow.value.phase != RecordingPhase.IDLE) return@withLock
            runtime.completedSaveFlow.value = null
            runtime.takeSeedForStart(carrying)
            runtime.startRequested = true
            lifecycleSupport.activateSessionIfPossible()
        }
    }

    override suspend fun onPermissionResult(grantedFine: Boolean) = onPermissionResult(grantedFine, carrying = null)

    override suspend fun onPermissionResult(grantedFine: Boolean, carrying: RecordingSeed?) = withContext(
        engineContext
    ) {
        engineMutex.withLock {
            locationFeed.refreshPermissionStatus()
            val current = runtime.stateFlow.value
            if (grantedFine && locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE) {
                if (current.phase == RecordingPhase.FAILED && current.sessionId == null) {
                    runtime.resetSession()
                }
                if (runtime.stateFlow.value.phase == RecordingPhase.IDLE) {
                    runtime.completedSaveFlow.value = null
                    runtime.takeSeedForStart(carrying)
                    runtime.startRequested = true
                }
                if (runtime.startRequested && runtime.stateFlow.value.sessionId == null) {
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
    }

    override suspend fun pause(expectedSessionId: String?) = withContext(engineContext) {
        engineMutex.withLock {
            if (expectedSessionId != null && runtime.stateFlow.value.sessionId != expectedSessionId) return@withLock
            lifecycleSupport.pause()
        }
    }

    override suspend fun resume(expectedSessionId: String?) = withContext(engineContext) {
        engineMutex.withLock {
            if (expectedSessionId != null && runtime.stateFlow.value.sessionId != expectedSessionId) return@withLock
            lifecycleSupport.resume()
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
        if (current.phase != RecordingPhase.FAILED || current.canRetrySave) return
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

    override suspend fun hasUnsettledRecording(): Boolean = state.value.isActive || journal.hasSession()

    override suspend fun recoverOpenSession(automaticallyResume: Boolean) = withContext(engineContext) {
        engineMutex.withLock {
            // The journal is left as it is for a launch that can save what it holds.
            if (libraryStorage.isDurable()) recoverySupport.recoverOpenSession(automaticallyResume)
        }
    }

    override suspend fun flushJournal() {
        applicationScope.async {
            engineMutex.withLock {
                if (!runtime.stateFlow.value.isActive) return@withLock
                journalQueue.drain()
                runCatching { journal.flush() }
                runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
            }
        }.await()
    }
}
