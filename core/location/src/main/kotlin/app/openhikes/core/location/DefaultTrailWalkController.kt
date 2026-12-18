package app.openhikes.core.location

import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.walkWasKept
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderPolicy
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.LocationFixPolicy
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Production [TrailWalkController] owning walk start/auto-start, coverage union accrual,
 * pause/resume/end persistence, elevation chart follow separation, off-trail prompts,
 * spoken junction warnings, and Android 16.0-safe Live Update notifications.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
internal class DefaultTrailWalkController @Inject constructor(
    private val clock: OpenHikesClock,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    weatherRepository: WeatherRepository,
    private val locationFeed: LocationFeed,
    private val recordingController: RecordingController,
    private val notificationController: LiveUpdateNotificationController,
    private val serviceBridge: RecordingServiceBridge,
    private val hikeReminderController: HikeReminderController,
    junctionProvider: TrailJunctionProvider,
    private val junctionVoice: JunctionVoice,
    appReviewPrompt: AppReviewPrompt,
    @ApplicationScope private val applicationScope: CoroutineScope
) : TrailWalkController {
    private val mutex = Mutex()
    private val junctionWarningsWriteMutex = Mutex()

    /**
     * Held across each *Follow This Trail* write and its applying to the walk, for every hike and
     * from every screen ([setAutoFollowEnabled]), and across forgetting a deleted hike's choice. Each
     * hike screen saves on the multi-threaded application scope, and a screen closed with Back can
     * still be saving while the hike's next screen saves: without one lock around both steps, the
     * second write could reach the walk first and leave the walk on the value the store no longer
     * holds. Lock order: this, then [mutex]; nothing holding [mutex] waits for this. Only a short
     * row update runs under this alone, never a fix.
     */
    private val autoFollowWriteMutex = Mutex()

    /** What the hiker last chose for Follow This Trail and junction warnings; see [HikerChoices]. */
    private val choices = HikerChoices()

    /**
     * Hike screens opened and closed, not yet applied. Each is applied by a coroutine on the
     * multi-threaded application scope, and a hike's screen closed right after it opened (or opened
     * again right after it closed) launches two that can reach the lock in either order. Whichever
     * runs first applies every change waiting, in the order the screens asked, so a later change is
     * never undone by an earlier one.
     */
    private val pendingForegroundChanges = ConcurrentLinkedQueue<ForegroundChange>()

    /** Guarded by [mutex]. */
    private var hasRestoredAtLaunch = false
    private val engineContext = applicationScope.coroutineContext.minusKey(Job)
    private val runtime = TrailWalkRuntimeState(
        hikeRepository = hikeRepository,
        weatherRepository = weatherRepository,
        locationFeed = locationFeed,
        notificationController = notificationController,
        serviceBridge = serviceBridge,
        hikeReminderController = hikeReminderController,
        junctionVoice = junctionVoice,
        isRecordingActive = { recordingController.state.value.isActive },
        // A walk that reached its trail's end is one of the moments the rating prompt follows.
        walkWasKept = appReviewPrompt::walkWasKept
    )
    private val junctionSupport = TrailWalkJunctionSupport(
        runtime = runtime,
        junctionProvider = junctionProvider,
        junctionVoice = junctionVoice,
        applicationScope = applicationScope,
        mutex = mutex,
        publishFlows = { publishFlowsLocked(clock.now().toEpochMilli()) }
    )
    private val recoverySupport = TrailWalkRecoverySupport(
        clock = clock,
        hikeRepository = hikeRepository,
        runtime = runtime,
        syncJunctionGuide = { junctionSupport.syncLocked() },
        publishFlows = { now -> publishFlowsLocked(now) }
    )
    private val phaseSupport = TrailWalkPhaseSupport(
        runtime = runtime,
        syncJunctionGuide = { junctionSupport.syncLocked() },
        publishFlows = { now -> publishFlowsLocked(now) }
    )
    private val sessionStateFlow = MutableStateFlow(TrailWalkSessionState())
    private val progressStateFlow = MutableStateFlow(TrailWalkProgressState())

    override val sessionState: StateFlow<TrailWalkSessionState> = sessionStateFlow.asStateFlow()
    override val progressState: StateFlow<TrailWalkProgressState> = progressStateFlow.asStateFlow()

    init {
        hikeReminderController.onPausedWalkWatchEnded = {
            applicationScope.launch {
                mutex.withLock {
                    runtime.syncLocationFeed()
                }
            }
        }
        hikeReminderController.onOffTrailQuestionChanged = { isAsked ->
            if (!runtime.suppressAsyncOffTrailCallback) {
                applicationScope.launch {
                    mutex.withLock {
                        val record = runtime.activeRecord
                        runtime.offTrailQuestion = if (isAsked && record?.phase == TrailWalkPhase.FOLLOWING) {
                            OffTrailQuestion(
                                hikeId = HikeId(record.hikeId),
                                trailTitle = runtime.walkedHike?.displayTitle.orEmpty(),
                                walkStartedAtEpochMillis = record.startedAtEpochMillis
                            )
                        } else {
                            null
                        }
                        publishFlowsLocked(clock.now().toEpochMilli())
                    }
                }
            }
        }
        applicationScope.launch {
            locationFeed.fixes.collect { fix ->
                mutex.withLock { handleIncomingFix(fix) }
            }
        }
        applicationScope.launch {
            userSettingsRepository.userSettings.collect { settings ->
                mutex.withLock {
                    runtime.distanceUnit = settings.distanceUnit
                    val enabled = choices.junctionWarnings(read = settings.junctionWarningsEnabled)
                    val changed = runtime.isJunctionWarningsEnabled != enabled
                    runtime.isJunctionWarningsEnabled = enabled
                    if (changed) {
                        junctionSupport.syncLocked()
                        publishFlowsLocked(clock.now().toEpochMilli())
                    }
                }
            }
        }
        applicationScope.launch {
            recordingController.completedSave.collect { saved ->
                if (saved != null) {
                    mutex.withLock { runtime.endedHikeIds.add(saved.hikeId) }
                }
            }
        }
        applicationScope.launch {
            recordingController.state
                .map { it.isActive }
                .distinctUntilChanged()
                .collect {
                    mutex.withLock {
                        locationFeed.refreshPermissionStatus()
                        runtime.syncLocationFeed()
                        publishFlowsLocked(clock.now().toEpochMilli())
                    }
                }
        }
        applicationScope.launch {
            junctionVoice.speechStatus.collect { status ->
                if (!runtime.suppressSpeechStatusCollect) {
                    mutex.withLock {
                        if (sessionStateFlow.value.junctionSpeechStatus != status) {
                            publishFlowsLocked(clock.now().toEpochMilli())
                        }
                    }
                }
            }
        }
        junctionSupport.observeCoverage()
    }

    override fun activeSeconds(): Double = runtime.activeRecord?.activeSeconds(clock.now().toEpochMilli()) ?: 0.0

    override suspend fun restoreAtLaunch() = withContext(engineContext) {
        mutex.withLock {
            if (!hasRestoredAtLaunch) {
                hasRestoredAtLaunch = true
                recoverySupport.restoreAtLaunchLocked()
            }
        }
    }

    override fun attachForegroundHike(hike: Hike, profile: RouteProfile) {
        pendingForegroundChanges.add(ForegroundChange.Attach(hike, profile))
        applyForegroundChanges()
    }

    override fun detachForegroundHike(hikeId: HikeId) {
        pendingForegroundChanges.add(ForegroundChange.Detach(hikeId))
        applyForegroundChanges()
    }

    /**
     * Applies every foreground change asked for and not yet applied, in the order they were asked
     * for; see [pendingForegroundChanges].
     */
    private fun applyForegroundChanges() {
        applicationScope.launch {
            mutex.withLock {
                var applied = false
                while (true) {
                    when (val change = pendingForegroundChanges.poll() ?: break) {
                        is ForegroundChange.Attach -> attachLocked(choices.applyTo(change.hike), change.profile)
                        is ForegroundChange.Detach -> detachLocked(change.hikeId)
                    }
                    applied = true
                }
                if (applied) {
                    runtime.syncLocationFeed()
                    publishFlowsLocked(clock.now().toEpochMilli())
                }
            }
        }
    }

    private suspend fun attachLocked(hike: Hike, profile: RouteProfile) {
        locationFeed.refreshPermissionStatus()
        val now = clock.now().toEpochMilli()
        runtime.foregroundHike = hike
        runtime.foregroundProfile = profile
        val active = runtime.activeRecord
        if (active != null && active.hikeId == hike.id.value) {
            if (!active.isAlong(hike.route)) {
                runtime.finishWalk(TrailWalkEndReason.ROUTE_CHANGED, now)
                junctionSupport.cancelLocked()
            } else {
                runtime.walkedHike = hike
                runtime.walkedProfile = profile
            }
        }
    }

    private fun detachLocked(hikeId: HikeId) {
        if (runtime.foregroundHike?.id == hikeId) {
            runtime.foregroundHike = null
            runtime.foregroundProfile = null
        }
        if (runtime.followMarkerHikeId == hikeId) {
            runtime.followMarkerHikeId = null
            runtime.followMarkerDistanceMeters = null
        }
    }

    override suspend fun startByHand(hikeId: HikeId): Boolean = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            endIfAbandonedLocked(now)
            if (!runtime.verifyFineLocationPermission()) {
                publishFlowsLocked(now)
                return@withLock false
            }
            val hike = resolveHikeLocked(hikeId)
            val profile = hike?.let { resolveProfileLocked(it) }
            val ready = hike != null && profile != null && runtime.canStartByHand(hike)
            if (!ready || profile.totalDistanceMeters <= 0.0) {
                return@withLock false
            }
            val started = TrailWalkRecord(
                hikeId = hike.id.value,
                startedAtEpochMillis = now,
                routeDistanceMeters = profile.totalDistanceMeters,
                routeRevision = TrailWalkRecord.routeRevision(hike.route),
                walkId = TrailWalkRecord.newWalkId()
            )
            activateFollowingWalkLocked(started, hike, profile, startNotice = null, byHand = true, now = now)
        }
    }

    override suspend fun pause(): Boolean = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            val current = runtime.activeRecord
            if (current == null || current.phase != TrailWalkPhase.FOLLOWING) {
                false
            } else {
                phaseSupport.pauseLocked(current, now)
            }
        }
    }

    override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            val current = runtime.activeRecord
            when {
                current == null || !current.matches(expectedWalk) || current.phase != TrailWalkPhase.FOLLOWING ->
                    TrailWalkPhaseChange.STALE
                phaseSupport.pauseLocked(current, now) -> TrailWalkPhaseChange.CHANGED
                else -> TrailWalkPhaseChange.REFUSED
            }
        }
    }

    override suspend fun resume(): Boolean = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            val current = runtime.activeRecord
            val canResume = current != null && current.phase == TrailWalkPhase.PAUSED
            when {
                !canResume -> false
                !runtime.verifyFineLocationPermission() -> {
                    publishFlowsLocked(now)
                    false
                }
                else -> phaseSupport.resumeLocked(current, now)
            }
        }
    }

    override suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            val current = runtime.activeRecord
            when {
                current == null || !current.matches(expectedWalk) || current.phase != TrailWalkPhase.PAUSED ->
                    TrailWalkPhaseChange.STALE
                !runtime.verifyFineLocationPermission() -> {
                    publishFlowsLocked(now)
                    TrailWalkPhaseChange.PERMISSION_DENIED
                }
                phaseSupport.resumeLocked(current, now) -> TrailWalkPhaseChange.CHANGED
                else -> TrailWalkPhaseChange.REFUSED
            }
        }
    }

    override suspend fun endWalk(expectedWalk: AskedWalkKey?): TrailWalkEnd = withContext(engineContext) {
        mutex.withLock {
            if (expectedWalk != null && !runtime.activeRecord.matches(expectedWalk)) {
                return@withLock TrailWalkEnd.Stale
            }
            val now = clock.now().toEpochMilli()
            val end = runtime.finishWalk(TrailWalkEndReason.ENDED, now)
            if (end !is TrailWalkEnd.Refused) {
                junctionSupport.cancelLocked()
            }
            publishFlowsLocked(now)
            end
        }
    }

    override suspend fun handOffToRecording(expectedWalk: AskedWalkKey): TrailWalkHandOff = withContext(engineContext) {
        mutex.withLock {
            if (!runtime.activeRecord.matches(expectedWalk)) return@withLock TrailWalkHandOff(TrailWalkEnd.Stale, null)
            val now = clock.now().toEpochMilli()
            val handOff = runtime.handOffToRecording(now)
            if (handOff.end !is TrailWalkEnd.Refused) junctionSupport.cancelLocked()
            publishFlowsLocked(now)
            handOff
        }
    }

    private fun TrailWalkRecord?.matches(expectedWalk: AskedWalkKey): Boolean = this != null &&
        HikeId(hikeId) == expectedWalk.hikeId &&
        startedAtEpochMillis == expectedWalk.startedAtEpochMillis

    override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean): Boolean = withContext(engineContext) {
        // The write and its applying are one step, so the walk remembers the value stored last.
        autoFollowWriteMutex.withLock {
            val stored = try {
                hikeRepository.trySetAutoFollowEnabled(hikeId, enabled)
            } catch (cancelled: CancellationException) {
                // Cancelled with the row written or not: remember no choice, so the next read decides.
                choices.forgetFollow(hikeId)
                throw cancelled
            }
            if (!stored) return@withLock false
            // Once stored, remembering it cannot be cancelled: a choice older than the store would win.
            withContext(NonCancellable) { applyStoredAutoFollow(hikeId, enabled) }
            true
        }
    }

    /** Remembers and applies a Follow value just stored; called holding [autoFollowWriteMutex]. */
    private suspend fun applyStoredAutoFollow(hikeId: HikeId, enabled: Boolean) = mutex.withLock {
        choices.followChanged(hikeId, enabled)
        if (enabled) {
            runtime.endedHikeIds.remove(hikeId)
        }
        if (runtime.foregroundHike?.id == hikeId) {
            runtime.foregroundHike = runtime.foregroundHike?.copy(autoFollowEnabled = enabled)
        }
        if (runtime.walkedHike?.id == hikeId) {
            runtime.walkedHike = runtime.walkedHike?.copy(autoFollowEnabled = enabled)
        }
        if (!enabled && runtime.pendingStart?.hikeId == hikeId.value) {
            runtime.pendingStart = null
        }
        runtime.syncLocationFeed()
        publishFlowsLocked(clock.now().toEpochMilli())
    }

    override fun onHikeDeleted(hikeId: HikeId) {
        applicationScope.launch {
            // After any Follow change stored before the delete has been remembered, never before.
            autoFollowWriteMutex.withLock { choices.forgetFollow(hikeId) }
            mutex.withLock {
                runtime.endedHikeIds.remove(hikeId)
                if (runtime.pendingStart?.hikeId == hikeId.value) runtime.pendingStart = null
                if (runtime.foregroundHike?.id == hikeId) {
                    runtime.foregroundHike = null
                    runtime.foregroundProfile = null
                }
                if (runtime.activeRecord?.hikeId == hikeId.value) {
                    runtime.clearActiveWalkState()
                    hikeReminderController.walkDidResumeOrEnd()
                    hikeReminderController.walkDidStopFollowing()
                    junctionSupport.cancelLocked()
                    notificationController.endFollowing()
                    if (!recordingController.state.value.isActive) {
                        serviceBridge.stopService()
                    }
                    runtime.syncLocationFeed()
                }
                publishFlowsLocked(clock.now().toEpochMilli())
            }
        }
    }

    override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) {
        applicationScope.launch {
            mutex.withLock {
                val now = clock.now().toEpochMilli()
                if (runtime.pendingStart?.hikeId == hikeId.value) runtime.pendingStart = null
                val active = runtime.activeRecord
                if (active != null && active.hikeId == hikeId.value && !active.isAlong(newRoute)) {
                    runtime.finishWalk(TrailWalkEndReason.ROUTE_CHANGED, now)
                    junctionSupport.cancelLocked()
                }
                publishFlowsLocked(now)
            }
        }
    }

    override fun dismissStartNotice() = launchLocked {
        runtime.startNotice = null
    }

    override fun keepFollowingAfterOffTrail(expectedWalk: AskedWalkKey?) = launchLocked {
        if (expectedWalk == null || runtime.offTrailQuestion?.walkKey == expectedWalk) {
            runtime.offTrailQuestion = null
        }
    }

    override fun consumeLastEndedWalk() = clearLastEndedWalk(walkId = null)

    override fun consumeLastEndedWalk(walkId: String) = clearLastEndedWalk(walkId = walkId)

    private fun clearLastEndedWalk(walkId: String?) = launchLocked {
        if (walkId == null || runtime.lastEndedWalk?.id == walkId) {
            runtime.lastEndedWalk = null
        }
    }

    override fun onLocationPermissionDenied(hasCoarse: Boolean) = launchLocked {
        runtime.recordLocationPermissionDenied(hasCoarse)
    }

    override fun dismissPermissionIssue() = launchLocked {
        runtime.permissionIssue = null
    }

    private fun launchLocked(block: suspend () -> Unit) {
        applicationScope.launch {
            mutex.withLock {
                block()
                publishFlowsLocked(clock.now().toEpochMilli())
            }
        }
    }

    override suspend fun setJunctionWarningsEnabled(enabled: Boolean): Boolean = withContext(engineContext) {
        // One write at a time, so the walk applies settings in the order they were stored.
        junctionWarningsWriteMutex.withLock {
            if (!userSettingsRepository.trySetJunctionWarningsEnabled(enabled)) return@withLock false
            mutex.withLock {
                choices.junctionWarningsChanged(enabled)
                runtime.isJunctionWarningsEnabled = enabled
                if (enabled) junctionSupport.onWarningsEnabledLocked()
                junctionSupport.syncLocked()
                publishFlowsLocked(clock.now().toEpochMilli())
            }
            true
        }
    }

    override fun retryJunctionSpeech() {
        applicationScope.launch {
            mutex.withLock {
                if (junctionSupport.retrySpeechLocked()) {
                    publishFlowsLocked(clock.now().toEpochMilli())
                }
            }
        }
    }

    override fun onAppForegrounded() {
        applicationScope.launch {
            mutex.withLock {
                val now = clock.now().toEpochMilli()
                locationFeed.refreshPermissionStatus()
                if (locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE) {
                    runtime.permissionIssue = null
                }
                endIfAbandonedLocked(now)
                if (runtime.isJunctionFeedParked) {
                    runtime.isJunctionFeedParked = false
                }
                junctionSupport.onForegroundedLocked()
                runtime.syncLocationFeed()
                publishFlowsLocked(now)
            }
        }
    }

    private suspend fun handleIncomingFix(fix: LocationFix) {
        val now = clock.now().toEpochMilli()
        endIfAbandonedLocked(now)
        val maxAccuracy = if (runtime.activeRecord?.phase == TrailWalkPhase.PAUSED) {
            HikeReminderPolicy.MAXIMUM_FIX_ACCURACY_METERS
        } else {
            RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        }
        val accepted = LocationFixPolicy.accepts(
            fix = fix,
            maximumAgeSeconds = LocationFixPolicy.FOREGROUND_MAXIMUM_AGE_SECONDS,
            maximumHorizontalAccuracyMeters = maxAccuracy,
            nowEpochMillis = now
        )
        if (!accepted) {
            publishFlowsLocked(now)
            return
        }
        val matchedAt = maxOf(fix.timestampEpochMillis, 0L).takeIf { it > 0L } ?: now
        val activeHike = runtime.walkedHike
        val activeProfile = runtime.walkedProfile
        if (runtime.activeRecord != null && activeHike != null && activeProfile != null) {
            processFixForActiveWalkLocked(fix, activeHike, activeProfile, matchedAt, now)
        } else {
            val fgHike = runtime.foregroundHike
            val fgProfile = runtime.foregroundProfile
            if (fgHike != null && fgProfile != null) {
                processFixForForegroundPreviewLocked(fix, fgHike, fgProfile, matchedAt, now)
            }
        }
        publishFlowsLocked(now)
    }

    private suspend fun processFixForActiveWalkLocked(
        fix: LocationFix,
        hike: Hike,
        profile: RouteProfile,
        matchedAt: Long,
        now: Long
    ) {
        val current = runtime.activeRecord ?: return
        val projection = profile.nearestPoint(
            coordinate = fix.coordinate,
            nearDistanceMeters = current.lastFollowedDistanceMeters,
            headingDegrees = LocationFixPolicy.course(fix)
        ) ?: return
        val onTrail = projection.offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        if (onTrail && hike.autoFollowEnabled && runtime.foregroundHike?.id == hike.id) {
            runtime.followMarkerHikeId = hike.id
            runtime.followMarkerDistanceMeters = projection.distanceAlongRouteMeters
        }
        runtime.evaluateOffTrailAndJunctions(fix, projection.distanceAlongRouteMeters, projection.offRouteMeters, now)
        if (!onTrail) {
            runtime.handleOffRouteForActiveWalk(current, now)
        } else {
            val completed = runtime.recordMatchedActiveFix(
                current = current,
                distanceAlongRoute = projection.distanceAlongRouteMeters,
                accuracyMeters = fix.horizontalAccuracyMeters,
                matchedAt = matchedAt,
                nowEpochMillis = now
            )
            if (completed) {
                junctionSupport.cancelLocked()
            }
        }
    }

    private suspend fun processFixForForegroundPreviewLocked(
        fix: LocationFix,
        hike: Hike,
        profile: RouteProfile,
        matchedAt: Long,
        now: Long
    ) {
        val projection = profile.nearestPoint(
            coordinate = fix.coordinate,
            nearDistanceMeters = runtime.pendingStart?.record?.lastFollowedDistanceMeters,
            headingDegrees = LocationFixPolicy.course(fix)
        ) ?: return
        val onTrail = projection.offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        if (!onTrail) {
            runtime.endedHikeIds.remove(hike.id)
            if (runtime.pendingStart?.hikeId == hike.id.value) runtime.pendingStart = null
            return
        }
        if (hike.autoFollowEnabled) {
            runtime.followMarkerHikeId = hike.id
            runtime.followMarkerDistanceMeters = projection.distanceAlongRouteMeters
        }
        val confirmed = runtime.advancePendingAutoStart(
            hike = hike,
            profile = profile,
            distanceMeters = projection.distanceAlongRouteMeters,
            accuracyMeters = fix.horizontalAccuracyMeters,
            matchedAt = matchedAt,
            nowEpochMillis = now
        )
        if (confirmed != null && runtime.verifyFineLocationPermission()) {
            activateFollowingWalkLocked(
                record = confirmed,
                hike = hike,
                profile = profile,
                startNotice = TrailWalkStartNotice(hikeId = hike.id, title = hike.displayTitle),
                byHand = false,
                now = now
            )
        }
    }

    /**
     * Starts [record] only once its first checkpoint is on disk, the way pause and resume treat
     * their milestones, so a walk the hiker sees is always one a relaunch can restore. A refused
     * write leaves nothing shown, posted, or running; a foreground service that then cannot start
     * takes the checkpoint back off disk. The start is felt only once the service runs; a start
     * [byHand] that could not happen is felt as refused, while an automatic one the hiker never
     * asked for stays silent.
     */
    private suspend fun activateFollowingWalkLocked(
        record: TrailWalkRecord,
        hike: Hike,
        profile: RouteProfile,
        startNotice: TrailWalkStartNotice?,
        byHand: Boolean,
        now: Long
    ): Boolean {
        if (!runtime.persistMilestone(record, now)) {
            if (byHand) runtime.signal(ActivityHaptic.FAILED)
            publishFlowsLocked(now)
            return false
        }
        runtime.adoptWalk(record, hike, profile)
        recordingController.letGoOfUnclaimedWalk()
        runtime.syncWalkPauseReminder(record, hike)
        runtime.startNotice = startNotice
        publishFlowsLocked(now)
        runtime.publishLiveUpdate(now)
        val serviceStarted = runtime.tryEnsureServiceStarted()
        when {
            serviceStarted -> {
                runtime.syncLocationFeed()
                junctionSupport.syncLocked()
                feelLocked(ActivityHaptic.BEGAN, now)
            }
            hikeRepository.saveWalkInProgress(hike.id, null).isSuccess -> {
                runtime.clearActiveWalkState()
                hikeReminderController.walkDidResumeOrEnd()
                hikeReminderController.walkDidStopFollowing()
                notificationController.endFollowing()
                runtime.syncLocationFeed()
                publishFlowsLocked(now)
            }
            // The first checkpoint can't be taken back, so a relaunch would restore this walk. Keep
            // it, paused like a restored walk whose service can't start, rather than report that it
            // never began.
            else -> recoverySupport.pauseWalkWithoutServiceLocked(record, hike, profile, now)
        }
        if (!serviceStarted && byHand) feelLocked(ActivityHaptic.FAILED, now)
        return serviceStarted || runtime.activeRecord?.hikeId == hike.id.value
    }

    private suspend fun endIfAbandonedLocked(nowEpochMillis: Long) {
        val current = runtime.activeRecord ?: return
        if (current.isAbandoned(nowEpochMillis)) {
            runtime.finishWalk(TrailWalkEndReason.ABANDONED, nowEpochMillis)
            junctionSupport.cancelLocked()
        }
    }

    private suspend fun resolveHikeLocked(hikeId: HikeId): Hike? = runtime.foregroundHike?.takeIf { it.id == hikeId }
        ?: hikeRepository.observeHike(hikeId).first()?.let(choices::applyTo)

    private fun resolveProfileLocked(hike: Hike): RouteProfile =
        runtime.foregroundProfile?.takeIf { runtime.foregroundHike?.id == hike.id }
            ?: RouteProfile.from(hike.route)

    /** Numbers [haptic] for the phone to feel once, and publishes it. */
    private fun feelLocked(haptic: ActivityHaptic, now: Long) {
        runtime.signal(haptic)
        publishFlowsLocked(now)
    }

    private fun publishFlowsLocked(nowEpochMillis: Long) {
        sessionStateFlow.value = runtime.currentSessionState()
        progressStateFlow.value = runtime.currentProgressState(nowEpochMillis)
    }
}

/** Stores a hike's Follow This Trail: false when storage fails, while cancellation still propagates. */
private suspend fun HikeRepository.trySetAutoFollowEnabled(hikeId: HikeId, enabled: Boolean): Boolean = try {
    setAutoFollowEnabled(hikeId, enabled).isSuccess
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

/** Stores whether junction warnings are on: false when storage fails, while cancellation still propagates. */
private suspend fun UserSettingsRepository.trySetJunctionWarningsEnabled(enabled: Boolean): Boolean = try {
    setJunctionWarningsEnabled(enabled)
    true
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

/** A hike screen opening or closing; see `DefaultTrailWalkController.pendingForegroundChanges`. */
private sealed interface ForegroundChange {
    data class Attach(val hike: Hike, val profile: RouteProfile) : ForegroundChange

    data class Detach(val hikeId: HikeId) : ForegroundChange
}
