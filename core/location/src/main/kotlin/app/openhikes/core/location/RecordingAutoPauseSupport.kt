package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.AutoPausePolicy
import app.openhikes.core.model.AutoPauseWatch
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.LocationFixPolicy
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingFixWindow
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPreparation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Bridges [AutoPauseWatch] decisions with [TrackJournal] backdated point truncation, timer ticks,
 * and held-fix replay when the hiker resumes walking.
 */
@Suppress("LongParameterList")
internal class RecordingAutoPauseSupport(
    private val runtime: RecordingSessionRuntime,
    private val engineMutex: Mutex,
    private val clock: OpenHikesClock,
    private val journal: TrackJournal,
    private val journalQueue: SerialTaskQueue,
    private val userSettingsRepository: UserSettingsRepository,
    private val launchConfigHolder: LaunchConfigHolder,
    private val hikeReminderController: HikeReminderController,
    private val motionFeed: MotionFeed,
    private val scope: CoroutineScope,
    private val onReplayFix: suspend (LocationFix, Long) -> Unit,
    private val onParkPausedSensors: () -> Unit,
    private val onApplyEnergyProfile: (isAutoPaused: Boolean, pauseJournalOnFailure: Boolean) -> Boolean,
    private val onLiveRebuilt: (List<RecordingPoint>) -> Unit = {}
) {
    private data class HeldFix(val fix: LocationFix, val receivedAtMillis: Long)

    private var watch: AutoPauseWatch = buildWatch()
    private val heldFixes = ArrayDeque<HeldFix>()
    private var timerJob: Job? = null
    private var refreshJob: Job? = null
    private var needsLiveRebuild: Boolean = false

    val isAutoPaused: Boolean
        get() = runtime.stateFlow.value.phase == RecordingPhase.PAUSED && runtime.stateFlow.value.isAutoPaused

    fun recreatePolicyIfNeeded() {
        val desiredStopSeconds = resolveStopSeconds()
        if (watch.policy.minimumStopSeconds != desiredStopSeconds) {
            watch = AutoPauseWatch(AutoPausePolicy.Standard.copy(minimumStopSeconds = desiredStopSeconds))
        }
    }

    suspend fun observeWhileRecording(fix: LocationFix, trustedElevation: Double?): Boolean {
        recreatePolicyIfNeeded()
        val enabled = runCatching { userSettingsRepository.userSettings.first().autoPauseEnabled }.getOrDefault(true)
        if (!enabled) {
            watch.reset()
            return false
        }
        val watchFix = AutoPauseWatch.Fix(
            latitude = fix.latitude,
            longitude = fix.longitude,
            timestampEpochMillis = fix.timestampEpochMillis,
            horizontalAccuracyMeters = fix.horizontalAccuracyMeters,
            elevationMeters = trustedElevation,
            speedMps = fix.speedMps,
            motion = currentMotion()
        )
        return when (val event = watch.observe(watchFix)) {
            is AutoPauseWatch.Event.Stopped -> beginAutoPause(event.sinceEpochMillis)
            is AutoPauseWatch.Event.Departed, null -> {
                scheduleCheck()
                false
            }
        }
    }

    suspend fun observeWhilePaused(fix: LocationFix, receivedAtMillis: Long) {
        val enabled = runCatching { userSettingsRepository.userSettings.first().autoPauseEnabled }.getOrDefault(true)
        val acceptedCurrent = enabled &&
            LocationFixPolicy.accepts(
                fix = fix,
                maximumAgeSeconds = LocationFixPolicy.FOREGROUND_MAXIMUM_AGE_SECONDS,
                nowEpochMillis = receivedAtMillis
            )
        when {
            !enabled -> takeOverAsManualPause()
            acceptedCurrent -> {
                val watchFix = AutoPauseWatch.Fix(
                    latitude = fix.latitude,
                    longitude = fix.longitude,
                    timestampEpochMillis = fix.timestampEpochMillis,
                    horizontalAccuracyMeters = fix.horizontalAccuracyMeters,
                    elevationMeters = null,
                    speedMps = fix.speedMps,
                    motion = currentMotion()
                )
                heldFixes.addLast(HeldFix(fix, receivedAtMillis))
                while (heldFixes.size > MAXIMUM_HELD_FIXES) {
                    heldFixes.removeFirst()
                }
                val event = watch.observe(watchFix) as? AutoPauseWatch.Event.Departed
                if (event != null) endAutoPause(event.sinceEpochMillis)
            }
        }
    }

    /**
     * Asks again whenever the motion sensors change their answer, as iOS does: a stop GPS cannot
     * see (indoors, under a cliff) is called once the phone says it is still, rather than only
     * when the one timer set for the decision rings. A walk heard here keeps a silent stretch from
     * being called a stop. Caller holds [engineMutex].
     */
    suspend fun motionChanged() {
        if (runtime.stateFlow.value.phase != RecordingPhase.RECORDING) return
        val enabled = runCatching { userSettingsRepository.userSettings.first().autoPauseEnabled }.getOrDefault(true)
        if (!enabled) return
        val event = watch.tick(
            nowEpochMillis = clock.now().toEpochMilli(),
            motion = currentMotion()
        )
        if (event is AutoPauseWatch.Event.Stopped) beginAutoPause(event.sinceEpochMillis) else scheduleCheck()
    }

    /**
     * Motion as the evidence stands now, not as last published: a stillness whose confirmation ran
     * out while the phone slept reads as unknown, so no decision rests on it.
     */
    private fun currentMotion(): AutoPauseWatch.Motion = AutoPauseWatch.Motion.from(motionFeed.currentState())

    fun takeOverAsManualPause() {
        if (!isAutoPaused) return
        reset()
        runtime.hasParkedPausedSensors = false
        hikeReminderController.recordingDidPause(
            anchor = runtime.lastAcceptedPoint?.coordinate,
            pausedAtEpochMillis = clock.now().toEpochMilli()
        )
        runtime.stateFlow.value = runtime.stateFlow.value.copy(isAutoPaused = false)
        onParkPausedSensors()
        runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
    }

    fun cancelRefresh() {
        refreshJob?.cancel()
        refreshJob = null
        needsLiveRebuild = false
    }

    fun reset() {
        timerJob?.cancel()
        timerJob = null
        cancelRefresh()
        heldFixes.clear()
        watch.reset()
        recreatePolicyIfNeeded()
    }

    private fun scheduleCheck() {
        val decisionMillis = watch.decisionEpochMillis
        val delayMillis = decisionMillis?.let { it - clock.now().toEpochMilli() } ?: 0L
        val shouldSchedule = timerJob?.isActive != true &&
            runtime.stateFlow.value.phase == RecordingPhase.RECORDING &&
            decisionMillis != null &&
            delayMillis > 0L
        if (!shouldSchedule) return

        timerJob = scope.launch {
            delay(delayMillis)
            // The phone may have slept until now: let the sensors deliver what they batched first.
            motionFeed.refresh()
            engineMutex.withLock {
                timerJob = null
                if (runtime.stateFlow.value.phase != RecordingPhase.RECORDING) return@withLock
                val enabled = runCatching {
                    userSettingsRepository.userSettings.first().autoPauseEnabled
                }.getOrDefault(true)
                if (!enabled) return@withLock
                val event = watch.tick(
                    nowEpochMillis = clock.now().toEpochMilli(),
                    motion = currentMotion()
                )
                if (event is AutoPauseWatch.Event.Stopped) {
                    beginAutoPause(event.sinceEpochMillis)
                } else {
                    scheduleCheck()
                }
            }
        }
    }

    private fun beginAutoPause(stoppedAtMillis: Long): Boolean {
        val sessionId = runtime.stateFlow.value.sessionId
        val shouldStart = when {
            sessionId == null -> false
            runtime.stateFlow.value.phase != RecordingPhase.RECORDING -> {
                watch.reset()
                false
            }
            else -> true
        }
        if (shouldStart && sessionId != null) {
            activateAutoPauseState(sessionId, stoppedAtMillis)
        }
        return shouldStart
    }

    private fun activateAutoPauseState(sessionId: String, stoppedAtMillis: Long) {
        timerJob?.cancel()
        timerJob = null
        heldFixes.clear()
        needsLiveRebuild = true
        runtime.stateFlow.value = runtime.stateFlow.value.copy(
            phase = RecordingPhase.PAUSED,
            isAutoPaused = true
        )
        // Register the auto-paused profile before truncating: a refusal keeps every accepted fix
        // and writes a plain pause instead, so the live route and the journal stay alike.
        if (!onApplyEnergyProfile(true, true)) {
            needsLiveRebuild = false
            return
        }
        journalQueue.enqueue {
            try {
                journal.pauseDiscardingPointsAfter(
                    atEpochMillis = stoppedAtMillis,
                    cutoffEpochMillis = stoppedAtMillis
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: TrackJournalException) {
                needsLiveRebuild = false
                runtime.fail(RecordingFailure.Storage(error.message ?: "Auto-pause journal write failed"))
            }
        }
        runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
        hikeReminderController.recordingDidAutoPause(stoppedAtMillis)
        refreshJob?.cancel()
        refreshJob = scope.launch {
            journalQueue.drain()
            val loaded = runCatching { journal.loadSession() }.getOrNull() ?: return@launch
            val normalized = RecordingPreparation.normalizedPoints(loaded.points)
            engineMutex.withLock {
                val canRebuild = runtime.stateFlow.value.sessionId == sessionId &&
                    runtime.stateFlow.value.phase != RecordingPhase.FAILED
                if (needsLiveRebuild && canRebuild) {
                    needsLiveRebuild = false
                    onLiveRebuilt(normalized)
                    runtime.rebuildLiveState(normalized)
                }
            }
        }
    }

    private suspend fun endAutoPause(resumedAtMillis: Long) {
        val walkedAway = heldFixes.filter { it.fix.timestampEpochMillis >= resumedAtMillis }
        heldFixes.clear()
        refreshJob?.cancel()
        refreshJob = null
        if (needsLiveRebuild) {
            needsLiveRebuild = false
            journalQueue.drain()
            val loaded = runCatching { journal.loadSession() }.getOrNull()
            if (loaded != null) {
                val normalized = RecordingPreparation.normalizedPoints(loaded.points)
                onLiveRebuilt(normalized)
                runtime.rebuildLiveState(normalized)
            }
        }
        runtime.pendingResumeFlag = true
        runtime.lastAcceptedPoint = null
        val existingWindow = runtime.fixWindow
        if (existingWindow != null) {
            existingWindow.reopen(resumedAtMillis)
        } else {
            runtime.fixWindow = RecordingFixWindow(resumedAtMillis)
        }
        val nextPhase = if (runtime.tracePoints.isEmpty()) RecordingPhase.WAITING_FOR_FIX else RecordingPhase.RECORDING
        runtime.stateFlow.value = runtime.stateFlow.value.copy(
            phase = nextPhase,
            isAutoPaused = false,
            failure = null,
            isLocationConfirmed = false
        )
        if (!onApplyEnergyProfile(false, false)) return
        hikeReminderController.recordingAutoPauseDidEnd()
        journalQueue.enqueue {
            try {
                journal.resume(resumedAtMillis)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: TrackJournalException) {
                runtime.fail(RecordingFailure.Storage(error.message ?: "Auto-resume journal write failed"))
            }
        }
        runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
        for (held in walkedAway) {
            onReplayFix(held.fix, held.receivedAtMillis)
        }
    }

    private fun resolveStopSeconds(): Double = launchConfigHolder.current.value.autoPauseSecondsOverride
        ?: AutoPausePolicy.DEFAULT_MINIMUM_STOP_SECONDS

    private fun buildWatch(): AutoPauseWatch =
        AutoPauseWatch(AutoPausePolicy.Standard.copy(minimumStopSeconds = resolveStopSeconds()))

    private companion object {
        const val MAXIMUM_HELD_FIXES = 64
    }
}
