package app.openhikes.core.location

import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.HikeClockUse
import app.openhikes.core.common.walkWasKept
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.ArrivalConfirmation
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.BackgroundAllowances
import app.openhikes.core.model.BackgroundAllowancesSource
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.BackgroundLocationAccessSource
import app.openhikes.core.model.FollowAnchor
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderPolicy
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.LocationFixPolicy
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailArrivalDecision
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.model.TrailWalkRecord
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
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
    private val clock: HikeClock,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    weatherRepository: WeatherRepository,
    private val locationFeed: LocationFeed,
    private val recordingController: RecordingController,
    private val notificationController: LiveUpdateNotificationController,
    private val outings: OutingOwner,
    private val hikeReminderController: HikeReminderController,
    junctionProvider: TrailJunctionProvider,
    private val junctionVoice: JunctionVoice,
    appReviewPrompt: AppReviewPrompt,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val giveUpAlarm: ArrivalGiveUpAlarm = ArrivalGiveUpAlarm.None,
    private val allowancesSource: BackgroundAllowancesSource = BackgroundAllowancesSource { BackgroundAllowances.ALL },
    private val accessSource: BackgroundLocationAccessSource =
        BackgroundLocationAccessSource { BackgroundLocationAccess.ALL_THE_TIME }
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
    private val choices = HikerChoices(hikeRepository::hikeGeneration)

    /**
     * Hike screens opened and closed, not yet applied. Each is applied by a coroutine on the
     * multi-threaded application scope, and a hike's screen closed right after it opened (or opened
     * again right after it closed) launches two that can reach the lock in either order. Whichever
     * runs first applies every change waiting, in the order the screens asked, so a later change is
     * never undone by an earlier one.
     */
    private val pendingForegroundChanges = ConcurrentLinkedQueue<ForegroundChange>()

    // Under mutex, keep only the line revision per edited hike until deletion or process exit.
    // Back or a second retained detail can still deliver an earlier copy after a fresh attachment.
    // A null revision means a conflicting read invalidated the last confirmation. Even a
    // snapshot of the old line must then be checked, including after leaving and returning.
    private val editedRevisions = mutableMapOf<HikeId, String?>()
    private var pendingVerification: Verification? = null
    private var verificationJob: Job? = null

    /** Guarded by [mutex]. */
    private var hasRestoredAtLaunch = false

    /** Gives an arrival up when its time is out, even with no fix to notice it. Guarded by [mutex]. */
    private var arrivalGiveUpJob: Job? = null

    /** Dismissal can withdraw this arrival while its first write holds [mutex]. Only a new arrival renews it. */
    private val eligibleArrival = AtomicReference<String?>()
    private var arrivalGeneration: Long? = null
    private var foregroundGeneration: Long? = null
    private val engineContext = applicationScope.coroutineContext.minusKey(Job)
    private val runtime = TrailWalkRuntimeState(
        clock = clock,
        hikeRepository = hikeRepository,
        weatherRepository = weatherRepository,
        locationFeed = locationFeed,
        notificationController = notificationController,
        outings = outings,
        hikeReminderController = hikeReminderController,
        junctionVoice = junctionVoice,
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
    private val phaseSupport = TrailWalkPhaseSupport(
        runtime = runtime,
        syncJunctionGuide = { junctionSupport.syncLocked() },
        publishFlows = { now -> publishFlowsLocked(now) }
    )
    private val recoverySupport = TrailWalkRecoverySupport(
        clock = clock,
        hikeRepository = hikeRepository,
        runtime = runtime,
        outings = outings,
        syncJunctionGuide = { junctionSupport.syncLocked() },
        waitForLocation = { now -> phaseSupport.locationWentOffLocked(now, now) },
        publishFlows = { now -> publishFlowsLocked(now) }
    )
    private val locationOffWatch = LocationOffWatch(
        locationFeed = locationFeed,
        clock = clock,
        onWentOff = { since ->
            mutex.withLock { phaseSupport.locationWentOffLocked(since, clock.now().toEpochMilli()) }
        },
        onCameBack = { mutex.withLock { locationCameBackLocked(clock.now().toEpochMilli()) } }
    )
    private val sessionStateFlow = MutableStateFlow(TrailWalkSessionState())
    private val openedTrailFlow = MutableStateFlow<OpenedTrail?>(null)

    // Verifying a conflicting line suspends the preview without opening the screen afresh.
    private var visitHikeId: HikeId? = null
    private var openedVisit = 0L
    private val progressStateFlow = MutableStateFlow(TrailWalkProgressState())

    // A cold process may be restoring a background walk or publishing its final widget.
    // Only opening the app releases that restriction, even after the session is cleared.
    @Volatile
    private var widgetMapsOnPhone = true

    /** The held clock that dated the first departure match. Never saved across a process restart. */
    private var departureEpochAtBootMillis: Long? = null

    override val sessionState: StateFlow<TrailWalkSessionState> = sessionStateFlow.asStateFlow()
    override val progressState: StateFlow<TrailWalkProgressState> = progressStateFlow.asStateFlow()
    override val openedTrail: StateFlow<OpenedTrail?> = openedTrailFlow.asStateFlow()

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
                            record.offTrailQuestion(runtime.walkedTitle)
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
            hikeReminderController.deliveredWalkWarnings.collect {
                mutex.withLock {
                    runtime.persistWarningChange()
                    if (runtime.isDeletedWalk()) publishFlowsLocked(clock.now().toEpochMilli())
                }
            }
        }
        applicationScope.launch { locationOffWatch.run() }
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
                    mutex.withLock {
                        // A late save must neither suppress a restored copy nor undo its own walk's ending.
                        if (saved.generation == hikeRepository.hikeGeneration(saved.hikeId)) {
                            runtime.endedGenerations[saved.hikeId] = saved.generation
                        }
                    }
                }
            }
        }
        applicationScope.launch {
            outings.claims.collect { claim ->
                mutex.withLock {
                    val now = clock.now().toEpochMilli()
                    // A recording outranks following, and a walk waiting to be confirmed too.
                    if (claim != RecordingClaim.NONE) {
                        // Recording can take a fresh clock. Do not mix departure fixes from before it
                        // with later ones that may now be stamped an hour earlier.
                        runtime.pendingStart = null
                        endArrivalLocked(now)
                    }
                    // The claim as it came, not as it is now: held up by a slow write, this may be the
                    // turn of a recording that is over again, and the walk is over for it all the same.
                    if (claim == RecordingClaim.THERE) giveWayLocked(now) else runtime.writeOwedEnding()
                    locationFeed.refreshPermissionStatus()
                    runtime.syncLocationFeed()
                    publishFlowsLocked(now)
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
        applicationScope.launch { followWalkedTitle() }
    }

    /**
     * Keeps the walk saying its trail's name as the library has it, whoever renames it and with the
     * hike's screen closed, such as a change that arrives through Google Drive. Only the name is
     * read: the line the walk measures itself along is never replaced from here. A hike deleted
     * meanwhile has no name to follow, and [onHikeDeleted] ends its walk.
     */
    private suspend fun followWalkedTitle() {
        sessionStateFlow
            .map { session -> session.walkedHikeId?.let { it to session.walkId } }
            .distinctUntilChanged()
            .collectLatest { walk ->
                val (hikeId, walkId) = walk ?: return@collectLatest
                hikeRepository.observeDisplayTitle(hikeId)
                    // The library cannot be read: the walk goes on under the name it has.
                    .catch { }
                    .filterNotNull()
                    .collect { title -> mutex.withLock { renameWalkLocked(walkId, title) } }
            }
    }

    /** What is still to be said about the walk, and a question or notice that is up, says [title]. */
    private fun renameWalkLocked(walkId: String?, title: String) {
        if (runtime.activeRecord?.durableWalkId != walkId || runtime.walkedTitle == title) return
        runtime.walkedTitle = title
        runtime.startNotice = runtime.startNotice?.copy(title = title)
        runtime.offTrailQuestion = runtime.offTrailQuestion?.copy(trailTitle = title)
        hikeReminderController.walkWasRenamed(title)
        val now = clock.now().toEpochMilli()
        publishFlowsLocked(now)
        runtime.publishLiveUpdate(now)
    }

    override fun activeSeconds(): Double = runtime.activeRecord?.activeSeconds(clock.now().toEpochMilli()) ?: 0.0

    /** Like recording recovery, this survives the screen closing even while waiting for the lock. */
    override suspend fun restoreAtLaunch() {
        withContext(engineContext + NonCancellable) {
            mutex.withLock { restoreOnceLocked() }
        }
    }

    private suspend fun restoreOnceLocked(): Boolean {
        if (!hasRestoredAtLaunch) {
            withContext(NonCancellable) {
                hasRestoredAtLaunch = recoverySupport.restoreAtLaunchLocked()
            }
        }
        return hasRestoredAtLaunch
    }

    override fun selectForegroundHike(hikeId: HikeId) {
        pendingForegroundChanges.add(ForegroundChange.Select(hikeId))
        applyForegroundChanges()
    }

    override fun attachForegroundHike(hike: Hike, profile: RouteProfile, generation: Long?) {
        // An untagged snapshot can only be trusted before the first deletion.
        val source = generation ?: hikeRepository.hikeGeneration(hike.id)?.takeIf { it == 0L }
        pendingForegroundChanges.add(ForegroundChange.Attach(hike, profile, source, runtime.isAppInForeground))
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
        applicationScope.launch { mutex.withLock { applyForegroundChangesLocked() } }
    }

    private suspend fun applyForegroundChangesLocked() {
        if (pendingForegroundChanges.isEmpty()) return
        while (true) {
            when (val change = pendingForegroundChanges.poll() ?: break) {
                is ForegroundChange.Select -> {
                    selectVisitLocked(change.hikeId, selectsTrail = true)
                    // No line yet, including when a second entry has the same ID.
                    detachLocked(change.hikeId)
                    endConflictingArrivalLocked(clock.now().toEpochMilli())
                }
                is ForegroundChange.Attach -> attachIfCurrentLocked(change, retry = false)
                is ForegroundChange.Retry -> {
                    if (pendingVerification === change.request && runtime.isAppInForeground) {
                        attachIfCurrentLocked(change.request.attachment, retry = true)
                    }
                }
                is ForegroundChange.Checked -> applyVerificationLocked(change)
                is ForegroundChange.Detach -> {
                    if (visitHikeId == change.hikeId) visitHikeId = null
                    detachLocked(change.hikeId)
                }
                is ForegroundChange.Edited -> routeChangedLocked(change.hikeId, change.revision)
            }
        }
        runtime.syncLocationFeed()
        publishFlowsLocked(clock.now().toEpochMilli())
    }

    // A hidden refresh can wait behind the service reply or first checkpoint until Near Trail
    // opens. It only returns to the screen if the notification hasn't selected its trail.
    private fun ForegroundChange.Attach.selectsTrail(): Boolean {
        val arriving = runtime.arrivingHike ?: return false
        return runtime.isAppInForeground && (wasInForeground || !hasQueuedVisit(arriving.id))
    }

    private fun hasQueuedVisit(hikeId: HikeId): Boolean =
        pendingForegroundChanges.any { it is ForegroundChange.Select && it.hikeId == hikeId }

    private fun selectVisitLocked(hikeId: HikeId, selectsTrail: Boolean) {
        // Opening another detail chooses that trail immediately, even while its line is checked.
        if (selectsTrail && runtime.arrivingHike?.let { it.id != hikeId } == true) {
            endArrivalLocked(clock.now().toEpochMilli())
        }
        if (visitHikeId != hikeId) {
            visitHikeId?.let(::detachLocked)
            visitHikeId = hikeId
            openedVisit += 1
        }
    }

    /**
     * The editor's commit can reach us before the detail even reads its new line. A conflicting
     * attachment may be that old read or a newer replacement from the library. Read again only
     * on conflict, including a different generation even if the line itself is unchanged.
     */
    private suspend fun attachIfCurrentLocked(change: ForegroundChange.Attach, retry: Boolean) {
        val hike = change.hike
        selectVisitLocked(hike.id, selectsTrail = change.selectsTrail())
        val waiting = pendingVerification?.attachment?.takeIf { it.hike.id == hike.id }
        cancelVerificationLocked()
        val revision = revisionOf(hike)
        val current = hikeRepository.hikeGeneration(hike.id)
        val sameLine = !hikeRepository.isRouteSuperseded(hike.id, revision) &&
            (hike.id !in editedRevisions || editedRevisions[hike.id] == revision)
        if (sameLine && change.generation == current) {
            attachLocked(choices.applyTo(hike), change.profile, change.generation, revision)
            return
        }

        // A conflict makes even the last confirmed line uncertain. Suspend its preview and
        // departure evidence now, so neither fixes nor Start can use it while Room is busy.
        // An older generation on the same line cannot invalidate a current confirmation.
        if (!sameLine) confirmLineLocked(hike.id, null)
        val request = Verification(change, retry)
        pendingVerification = request
        verificationJob = applicationScope.launch {
            val generation = hikeRepository.hikeGeneration(hike.id)
            val saved = hikeRepository.readTrailForWalk(hike.id).map { stored ->
                stored?.let {
                    val prepared = change.profileFor(it) ?: waiting?.profileFor(it) ?: RouteProfile.from(it.route)
                    ForegroundChange.Attach(it, prepared, generation, change.wasInForeground)
                }
            }
            pendingForegroundChanges.add(ForegroundChange.Checked(request, saved, generation))
            applyForegroundChanges()
        }
    }

    private suspend fun applyVerificationLocked(change: ForegroundChange.Checked) {
        val request = change.request
        if (pendingVerification !== request) return
        val hikeId = request.attachment.hike.id
        val saved = change.saved.getOrNull()
        val expired = saved != null && hikeRepository.isRouteSuperseded(hikeId, revisionOf(saved.hike))
        val restored = change.generation != hikeRepository.hikeGeneration(hikeId)
        when {
            restored && !request.retry -> attachIfCurrentLocked(request.attachment, retry = true)
            change.saved.isFailure || expired || restored -> {
                request.failed = true
                if (!request.retry && runtime.isAppInForeground) retryVerificationLocked(request)
            }
            else -> {
                cancelVerificationLocked(hikeId)
                if (saved == null || hikeId in editedRevisions) confirmLineLocked(hikeId, saved?.hike)
                if (saved != null) attachLocked(choices.applyTo(saved.hike), saved.profile, saved.generation)
            }
        }
    }

    private fun ForegroundChange.Attach.profileFor(stored: Hike): RouteProfile? =
        profile.takeIf { hike.route == stored.route }

    private fun confirmLineLocked(hikeId: HikeId, stored: Hike?) {
        val revision = stored?.let { TrailWalkRecord.routeRevision(it.route) }
        if (revision == null || revision != editedRevisions[hikeId]) {
            // Suspend only the preview. An active walk owns its own hike, profile and anchor.
            detachLocked(hikeId)
            withdrawOutdatedStartsLocked(hikeId, revision, clock.now().toEpochMilli())
            editedRevisions[hikeId] = revision
        }
    }

    private fun retryVerificationLocked(change: Verification) {
        // One timed attempt outside the lock, behind any release or edit. A longer outage
        // waits for a new attachment or the next return to the foreground.
        verificationJob = applicationScope.launch {
            delay(ATTACH_RETRY_MILLIS)
            pendingForegroundChanges.add(ForegroundChange.Retry(change))
            applyForegroundChanges()
        }
    }

    private fun cancelVerificationLocked(hikeId: HikeId? = null) {
        if (hikeId != null && pendingVerification?.attachment?.hike?.id != hikeId) return
        verificationJob?.cancel()
        verificationJob = null
        pendingVerification = null
    }

    private fun revisionOf(hike: Hike): String =
        runtime.foregroundRevision?.takeIf { runtime.foregroundHike?.route === hike.route }
            ?: TrailWalkRecord.routeRevision(hike.route)

    private suspend fun attachLocked(
        hike: Hike,
        profile: RouteProfile,
        generation: Long?,
        revision: String = revisionOf(hike)
    ) {
        locationFeed.refreshPermissionStatus()
        val now = clock.now().toEpochMilli()
        if (generation != hikeRepository.hikeGeneration(hike.id)) return
        val changedGeneration = generation != foregroundGeneration
        if (changedGeneration && runtime.pendingStart?.hikeId == hike.id.value) {
            runtime.pendingStart = null
        }
        foregroundGeneration = generation
        endRestoredArrivalLocked(now)
        openedTrailFlow.value = OpenedTrail(hike, openedVisit)
        // Cache the marker's line at attachment. Metadata changes keep its distance, and
        // neither fixes nor progress ticks need to hash a long trail.
        if (runtime.arrivalConfirmation?.let { it.hikeId == hike.id && it.routeRevision != revision } == true) {
            endArrivalLocked(now)
        }
        if (runtime.foregroundRevision != revision || changedGeneration) runtime.followMarkerDistanceMeters = null
        runtime.foregroundRevision = revision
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
        // A preview owns its departure fixes. Near Trail keeps its own evidence while a detail loads.
        if (runtime.pendingStart?.hikeId == hikeId.value) runtime.pendingStart = null
        cancelVerificationLocked(hikeId)
        if (runtime.foregroundHike?.id == hikeId) {
            runtime.foregroundHike = null
            runtime.foregroundProfile = null
            runtime.foregroundRevision = null
            runtime.followMarkerDistanceMeters = null
        }
    }

    override suspend fun startByHand(hikeId: HikeId, expectedGeneration: Long?): Boolean =
        startForGeneration(hikeId, expectedGeneration ?: hikeRepository.hikeGeneration(hikeId))

    private suspend fun startForGeneration(hikeId: HikeId, generation: Long?): Boolean = withContext(engineContext) {
        mutex.withLock {
            if (!restoreOnceLocked()) return@withLock false
            val now = clock.now().toEpochMilli()
            settleEndedWalksLocked(now)
            if (!runtime.location.verifyFinePermission()) {
                publishFlowsLocked(now)
                return@withLock false
            }
            // Start may win the lock after the editor closes. A cancelled Start still owes
            // the foreground changes it took from the application queue.
            withContext(NonCancellable) { applyForegroundChangesLocked() }
            if (runtime.activeRecord != null) return@withLock false
            val hike = resolveHikeLocked(hikeId, generation)
            val profile = hike?.let { resolveProfileLocked(it) }
            val ready = hike != null && profile != null && runtime.canStartByHand(hike)
            if (!ready || profile.totalDistanceMeters <= 0.0) {
                return@withLock false
            }
            // The walk begins with the tap, by the phone's time now, not by that of any fix before it.
            clock.release(HikeClockUse.SETTING_OFF)
            clock.hold(HikeClockUse.FOLLOWING)
            val startedAt = clock.now().toEpochMilli()
            val started = TrailWalkRecord(
                hikeId = hike.id.value,
                startedAtEpochMillis = startedAt,
                routeDistanceMeters = profile.totalDistanceMeters,
                routeRevision = TrailWalkRecord.routeRevision(hike.route),
                walkId = TrailWalkRecord.newWalkId()
            )
            activateFollowingWalkLocked(
                started,
                hike,
                profile,
                startNotice = null,
                byHand = true,
                now = startedAt,
                generation = generation
            ) != WalkActivation.NOT_STARTED
        }
    }

    override suspend fun confirmArrival(hike: Hike, generation: Long?): TrailArrivalStart = withContext(engineContext) {
        val expectedGeneration = generation ?: hikeRepository.hikeGeneration(hike.id)
        mutex.withLock {
            if (!restoreOnceLocked()) return@withLock TrailArrivalStart.NOT_STARTED
            // A delivery reads its armed hike before taking this lock. The hiker may already
            // have opened another trail whose line is still being verified.
            withContext(NonCancellable) { applyForegroundChangesLocked() }
            val current = choices.applyTo(hike)
            val revision = revisionOf(current)
            val now = clock.now().toEpochMilli()
            settleEndedWalksLocked(now)
            endRestoredArrivalLocked(now)
            when {
                !hasArrivalAccess() -> {
                    endArrivalLocked(now)
                    TrailArrivalStart.NOT_STARTED
                }
                expectedGeneration != hikeRepository.hikeGeneration(hike.id) ->
                    TrailArrivalStart.NOT_STARTED
                conflictsWithSelection(current.id, revision) -> TrailArrivalStart.NOT_STARTED
                runtime.arrivalConfirmation?.routeRevision == revision -> {
                    if (mayConfirmArrival(current, revision)) {
                        TrailArrivalStart.CONFIRMING
                    } else {
                        endArrivalLocked(now)
                        TrailArrivalStart.NOT_STARTED
                    }
                }
                !runtime.canAutoStart(current) ||
                    !runtime.location.verifyFinePermission() -> {
                    publishFlowsLocked(now)
                    TrailArrivalStart.NOT_STARTED
                }
                else -> beginArrivalLocked(current, revision, expectedGeneration, now)
            }
        }
    }

    private fun conflictsWithSelection(hikeId: HikeId, revision: String): Boolean {
        val arrival = runtime.arrivalConfirmation
        if (arrival != null && arrival.hikeId != hikeId) return true
        // A commit can reach the armed watch before its editor callback or a retained
        // detail's verification. Only a known commit can overrule those cached lines.
        val changed = arrival != null && arrival.routeRevision != revision
        val uncertain = hikeId in editedRevisions && editedRevisions[hikeId] != revision
        return conflictsWithVisit(hikeId, revision, requireProfile = runtime.arrivingHike == null || changed) ||
            ((changed || uncertain) && !hikeRepository.isCommittedRoute(hikeId, revision)) ||
            !hikeRepository.mayStartOnRoute(hikeId, revision)
    }

    // A new delivery needs the visible line. An arrival already under way has its own
    // line and departure evidence while the detail opened from Near Trail is loading.
    private fun conflictsWithVisit(hikeId: HikeId, revision: String?, requireProfile: Boolean = false): Boolean {
        val visit = visitHikeId ?: return false
        // The service reply or first checkpoint can hold the lock while Near Trail opens.
        // Its selection is already queued but cannot replace the previous visit until we return.
        return when {
            !runtime.isAppInForeground -> false
            visit == hikeId -> runtime.foregroundRevision?.let { it != revision } ?: requireProfile
            requireProfile -> true
            else -> !hasQueuedVisit(hikeId)
        }
    }

    private fun endRestoredArrivalLocked(now: Long) {
        val arriving = runtime.arrivingHike ?: return
        if (arrivalGeneration != hikeRepository.hikeGeneration(arriving.id)) endArrivalLocked(now)
    }

    private fun endConflictingArrivalLocked(now: Long) {
        endRestoredArrivalLocked(now)
        val arrival = runtime.arrivalConfirmation ?: return
        if (conflictsWithVisit(arrival.hikeId, arrival.routeRevision) ||
            hikeRepository.isRouteSuperseded(arrival.hikeId, arrival.routeRevision)
        ) {
            endArrivalLocked(now)
        }
    }

    /**
     * Asks for the location service first, inside the few seconds Android allows the delivery that
     * brought the arrival to start one, and only then reads the line's profile the fixes are matched
     * against. Nothing is written: until the hiker sets off there is no walk to keep.
     */
    private suspend fun beginArrivalLocked(
        hike: Hike,
        revision: String,
        generation: Long?,
        now: Long
    ): TrailArrivalStart {
        // A new line needs fresh evidence and a fresh deadline. Keep the service Android
        // already granted while replacing its notification and bounded GPS request.
        val hasService = runtime.arrivalConfirmation != null
        if (hasService) clearArrivalLocked()
        // Let an expired departure go before this arrival takes its own hold.
        keepClockLocked()
        val beganAtElapsed = clock.monotonicMillis()
        arrivalGeneration = generation
        runtime.arrivingHike = hike
        val arrivalId = UUID.randomUUID().toString()
        runtime.arrivalId = arrivalId
        eligibleArrival.set(arrivalId)
        publishFlowsLocked(now)
        runtime.publishArrivalUpdate()
        val serviceStarted = hasService || runtime.location.tryEnsureServiceStarted()
        val profile = if (serviceStarted) RouteProfile.from(hike.route) else null
        val outcome = when {
            !mayConfirmArrival(hike, revision) -> TrailArrivalStart.NOT_STARTED
            !serviceStarted -> TrailArrivalStart.SERVICE_REFUSED
            profile == null || profile.totalDistanceMeters <= 0.0 -> TrailArrivalStart.NOT_STARTED
            else -> {
                val confirmation = ArrivalConfirmation.begin(
                    hikeId = hike.id,
                    profile = profile,
                    routeRevision = revision,
                    nowElapsedMillis = beganAtElapsed
                )
                runtime.arrivalProfile = profile
                runtime.arrivalConfirmation = confirmation
                val registration = runtime.syncLocationFeed()
                when {
                    !mayConfirmArrival(hike, revision) -> TrailArrivalStart.NOT_STARTED
                    registration is LocationRegistrationResult.PermissionDenied -> TrailArrivalStart.NOT_STARTED
                    registration is LocationRegistrationResult.Registered -> {
                        keepClockLocked()
                        giveUpArrivalLater(confirmation)
                        TrailArrivalStart.CONFIRMING
                    }
                    else -> TrailArrivalStart.SERVICE_REFUSED
                }
            }
        }
        if (outcome != TrailArrivalStart.CONFIRMING) endArrivalLocked(now)
        return outcome
    }

    private fun hasArrivalAccess(): Boolean =
        allowancesSource.current().notifications && accessSource.current().canWatch

    // Both a grant and a refusal spend the arrival. Android can answer after a change of
    // permission, a new selection, or even a deletion and restore of the very same line.
    private fun mayConfirmArrival(hike: Hike, revision: String): Boolean {
        val arrivalId = runtime.arrivalId ?: return false
        return hasArrivalAccess() &&
            runtime.location.verifyFinePermission() &&
            runtime.canAutoStart(hike) &&
            eligibleArrival.get() == arrivalId &&
            !hasPendingSelection(hike.id.value, fromArrival = true) &&
            !hasConflictingEdit(hike.id.value, revision) &&
            !conflictsWithSelection(hike.id, revision) &&
            arrivalGeneration == hikeRepository.hikeGeneration(hike.id)
    }

    override suspend fun dismissArrival() {
        // Do this before even dispatching to the engine. A later grant cannot revive this arrival.
        val arrival = sessionState.value.arrivingTrail ?: return
        eligibleArrival.compareAndSet(arrival.arrivalId, null)
        dismissArrival(arrival.hikeId, arrival.arrivalId)
    }

    override suspend fun dismissArrival(expectedHikeId: HikeId, expectedArrivalId: String): Boolean =
        withContext(engineContext) {
            mutex.withLock {
                if (
                    expectedArrivalId.isBlank() ||
                    runtime.arrivingHike?.id != expectedHikeId ||
                    runtime.arrivalId != expectedArrivalId
                ) {
                    false
                } else {
                    endArrivalLocked(clock.now().toEpochMilli())
                    true
                }
            }
        }

    override suspend fun giveUpArrivalIfDue() = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            if (runtime.arrivalConfirmation?.hasGivenUp(clock.monotonicMillis()) == true) endArrivalLocked(now)
        }
    }

    /**
     * Ends [confirmation] when its time is up, unless it already ended or became a walk: on a timer
     * while the phone is awake, and on [giveUpAlarm] when it slept through it.
     */
    private fun giveUpArrivalLater(confirmation: ArrivalConfirmation) {
        giveUpAlarm.schedule(confirmation.givesUpAtElapsedMillis)
        arrivalGiveUpJob?.cancel()
        arrivalGiveUpJob = applicationScope.launch {
            delay(ArrivalConfirmation.GIVE_UP_AFTER_MILLIS)
            mutex.withLock {
                if (runtime.arrivalConfirmation?.beganAtElapsedMillis == confirmation.beganAtElapsedMillis) {
                    arrivalGiveUpJob = null
                    endArrivalLocked(clock.now().toEpochMilli())
                }
            }
        }
    }

    /**
     * Ends an arrival that did not become a walk, leaving nothing behind: no walk, no saved
     * progress, and no notification or service unless a walk or recording still needs them.
     */
    private fun endArrivalLocked(now: Long) {
        if (runtime.arrivingHike == null) return
        clearArrivalLocked()
        if (runtime.activeRecord == null) {
            notificationController.endFollowing()
            runtime.location.letGoOfService()
        }
        runtime.syncLocationFeed()
        publishFlowsLocked(now)
    }

    private fun clearArrivalLocked() {
        arrivalGiveUpJob?.cancel()
        arrivalGiveUpJob = null
        giveUpAlarm.cancel()
        arrivalGeneration = null
        runtime.clearArrival()
    }

    override suspend fun pause(): Boolean = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            val current = currentWalkLocked()
            if (current == null || !canPauseLocked(current)) {
                false
            } else {
                phaseSupport.pauseLocked(current, now)
            }
        }
    }

    override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            val current = currentWalkLocked()
            when {
                current == null || !current.matches(expectedWalk) || !canPauseLocked(current) ->
                    TrailWalkPhaseChange.STALE
                phaseSupport.pauseLocked(current, now) -> TrailWalkPhaseChange.CHANGED
                else -> TrailWalkPhaseChange.REFUSED
            }
        }
    }

    override suspend fun resume(): Boolean = withContext(engineContext) {
        mutex.withLock {
            val now = clock.now().toEpochMilli()
            val current = currentWalkLocked()
            val canResume = current != null && current.phase == TrailWalkPhase.PAUSED
            when {
                !canResume -> false
                !runtime.location.verifyFinePermission() -> {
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
            val current = currentWalkLocked()
            when {
                current == null || !current.matches(expectedWalk) || current.phase != TrailWalkPhase.PAUSED ->
                    TrailWalkPhaseChange.STALE
                !runtime.location.verifyFinePermission() -> {
                    publishFlowsLocked(now)
                    TrailWalkPhaseChange.PERMISSION_DENIED
                }
                phaseSupport.resumeLocked(current, now) -> TrailWalkPhaseChange.CHANGED
                runtime.location.permissionIssue != null -> TrailWalkPhaseChange.PERMISSION_DENIED
                else -> TrailWalkPhaseChange.REFUSED
            }
        }
    }

    override suspend fun pause(expectedWalk: AskedWalkKey, expectedWalkId: String): TrailWalkPhaseChange =
        withContext(engineContext) {
            mutex.withLock {
                val current = currentWalkLocked()
                when {
                    current == null ||
                        !current.matches(expectedWalk, expectedWalkId) ||
                        !canPauseLocked(current) -> TrailWalkPhaseChange.STALE
                    phaseSupport.pauseLocked(current, clock.now().toEpochMilli()) -> TrailWalkPhaseChange.CHANGED
                    else -> TrailWalkPhaseChange.REFUSED
                }
            }
        }

    override suspend fun resume(expectedWalk: AskedWalkKey, expectedWalkId: String): TrailWalkPhaseChange =
        withContext(engineContext) {
            mutex.withLock {
                val now = clock.now().toEpochMilli()
                val current = currentWalkLocked()
                when {
                    current == null ||
                        !current.matches(expectedWalk, expectedWalkId) ||
                        current.phase != TrailWalkPhase.PAUSED -> TrailWalkPhaseChange.STALE
                    !runtime.location.verifyFinePermission() -> {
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

    /** A delayed deletion must not let a command on the old walk restart the location service. */
    private fun currentWalkLocked(): TrailWalkRecord? {
        if (runtime.isDeletedWalk()) publishFlowsLocked(clock.now().toEpochMilli())
        return runtime.activeRecord
    }

    /** The hiker can pause a walk that follows, and one that would go on by itself once Location is on. */
    private fun canPauseLocked(current: TrailWalkRecord): Boolean =
        current.phase == TrailWalkPhase.FOLLOWING || runtime.isLocationOff

    private fun TrailWalkRecord?.matches(expectedWalk: AskedWalkKey): Boolean = this != null &&
        HikeId(hikeId) == expectedWalk.hikeId &&
        startedAtEpochMillis == expectedWalk.startedAtEpochMillis

    private fun TrailWalkRecord.matches(expectedWalk: AskedWalkKey, expectedWalkId: String): Boolean =
        expectedWalkId.isNotBlank() && matches(expectedWalk) && durableWalkId == expectedWalkId

    override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean, expectedGeneration: Long?): Boolean {
        val generation = expectedGeneration ?: hikeRepository.hikeGeneration(hikeId)
        return storeFollow(hikeId, enabled) {
            try {
                hikeRepository.trySetAutoFollowEnabled(hikeId, enabled, generation)
            } catch (cancelled: CancellationException) {
                // A local write may have landed without returning. Let the next read decide.
                choices.forgetFollow(hikeId)
                throw cancelled
            }
        }
    }

    override suspend fun commitSyncedFollow(hikeId: HikeId, enabled: Boolean, commit: suspend () -> Boolean): Boolean =
        storeFollow(hikeId, enabled, commit)

    private suspend fun storeFollow(hikeId: HikeId, enabled: Boolean, write: suspend () -> Boolean): Boolean =
        withContext(engineContext) {
            // The write and its applying are one step, so the walk remembers the value stored last.
            autoFollowWriteMutex.withLock {
                val generation = hikeRepository.hikeGeneration(hikeId)
                val stored = write()
                if (!stored) return@withLock false
                // Once stored, remembering it cannot be cancelled: a choice older than the store would win.
                withContext(NonCancellable) { applyStoredAutoFollow(hikeId, enabled, generation) }
                true
            }
        }

    /** Remembers and applies a Follow value just stored; called holding [autoFollowWriteMutex]. */
    private suspend fun applyStoredAutoFollow(hikeId: HikeId, enabled: Boolean, generation: Long?) = mutex.withLock {
        // A deletion and restore can overtake the write's reply. The new row supplies its own choice.
        if (generation != hikeRepository.hikeGeneration(hikeId)) return@withLock
        choices.followChanged(hikeId, enabled, generation)
        if (enabled) {
            runtime.endedGenerations.remove(hikeId)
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
        if (!enabled && runtime.arrivingHike?.id == hikeId) endArrivalLocked(clock.now().toEpochMilli())
        runtime.syncLocationFeed()
        publishFlowsLocked(clock.now().toEpochMilli())
    }

    override fun onHikeDeleted(hikeId: HikeId) {
        applicationScope.launch {
            // After any Follow change stored before the delete has been remembered, never before.
            autoFollowWriteMutex.withLock {
                if (hikeRepository.hikeGeneration(hikeId) == null) choices.forgetFollow(hikeId)
            }
            mutex.withLock {
                // Both locks can queue behind a restore, even one bringing back the identical line.
                endRestoredArrivalLocked(clock.now().toEpochMilli())
                val restored = hikeRepository.hikeGeneration(hikeId)
                val active = runtime.activeRecord?.hikeId == hikeId.value
                if (restored != null && (!active || runtime.walkGeneration == restored)) return@withLock
                if (restored == null) forgetDeletedTrailLocked(hikeId)
                if (active) {
                    runtime.letGoOfWalk()
                    junctionSupport.cancelLocked()
                }
                // Said first: with the database busy, the map would go on offering a walk whose hike is gone.
                publishFlowsLocked(clock.now().toEpochMilli())
                // A checkpoint written while the hike went has put its row back.
                hikeRepository.saveWalkInProgress(hikeId, null)
            }
        }
    }

    private fun forgetDeletedTrailLocked(hikeId: HikeId) {
        detachLocked(hikeId)
        if (visitHikeId == hikeId) visitHikeId = null
        editedRevisions.remove(hikeId)
        runtime.endedGenerations.remove(hikeId)
        if (runtime.arrivingHike?.id == hikeId) endArrivalLocked(clock.now().toEpochMilli())
        if (openedTrailFlow.value?.hike?.id == hikeId) openedTrailFlow.value = null
    }

    override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) {
        pendingForegroundChanges.add(ForegroundChange.Edited(hikeId, newRoute))
        applyForegroundChanges()
    }

    private suspend fun routeChangedLocked(hikeId: HikeId, revision: String) {
        // The editor leaves the same detail in the foreground. Until it has measured the saved
        // line, Start must read from the library. Keep an already updated attachment intact.
        if (hikeRepository.isRouteSuperseded(hikeId, revision)) return
        val waiting = pendingVerification?.attachment?.takeIf { it.hike.id == hikeId }
        cancelVerificationLocked(hikeId)
        editedRevisions[hikeId] = revision
        val foreground = runtime.foregroundHike
        if (foreground?.id == hikeId && TrailWalkRecord.routeRevision(foreground.route) != revision) {
            detachLocked(hikeId)
        }
        if (waiting != null && TrailWalkRecord.routeRevision(waiting.hike.route) == revision) {
            attachIfCurrentLocked(waiting, retry = false)
        }
        val now = clock.now().toEpochMilli()
        withdrawOutdatedStartsLocked(hikeId, revision, now)
        val active = runtime.activeRecord
        if (active != null && active.hikeId == hikeId.value && !active.isAlongRevision(revision)) {
            runtime.finishWalk(TrailWalkEndReason.ROUTE_CHANGED, now)
            junctionSupport.cancelLocked()
        }
    }

    // The committed line can already have supplied fixes before its callback arrives.
    private fun withdrawOutdatedStartsLocked(hikeId: HikeId, revision: String?, now: Long) {
        val pending = runtime.pendingStart
        if (pending != null && pending.hikeId == hikeId.value && pending.record.routeRevision != revision) {
            runtime.pendingStart = null
        }
        val arrival = runtime.arrivalConfirmation
        if (arrival != null && arrival.hikeId == hikeId && arrival.routeRevision != revision) endArrivalLocked(now)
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
        runtime.location.recordLocationPermissionDenied(hasCoarse)
    }

    override fun dismissPermissionIssue() = launchLocked {
        runtime.location.permissionIssue = null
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
            // Begun, it is finished even if its screen closes: stored but not applied, the choice before it
            // would outrank the store until the next launch.
            withContext(NonCancellable) {
                userSettingsRepository.trySetJunctionWarningsEnabled(enabled)
                    .also { isStored -> if (isStored) applyStoredJunctionWarnings(enabled) }
            }
        }
    }

    /** Remembers and applies a junction warnings value just stored; called holding [junctionWarningsWriteMutex]. */
    private suspend fun applyStoredJunctionWarnings(enabled: Boolean) = mutex.withLock {
        choices.junctionWarningsChanged(enabled)
        runtime.isJunctionWarningsEnabled = enabled
        if (enabled) junctionSupport.onWarningsEnabledLocked()
        junctionSupport.syncLocked()
        publishFlowsLocked(clock.now().toEpochMilli())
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

    override fun keepsWidgetMapsOnPhone(): Boolean =
        !runtime.isOnScreen && (sessionState.value.isConfirmingArrival || widgetMapsOnPhone)

    override fun keepsPositionOnPhone(): Boolean =
        !runtime.isOnScreen && sessionState.value.let { !it.isWalkActive || it.usesPhoneDataOnly }

    override fun onAppForegrounded() {
        runtime.isAppInForeground = true
        runtime.hasBeenOnScreen = true
        widgetMapsOnPhone = false
        applicationScope.launch {
            mutex.withLock {
                val now = clock.now().toEpochMilli()
                locationFeed.refreshPermissionStatus()
                if (locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE) {
                    runtime.location.permissionIssue = null
                }
                settleEndedWalksLocked(now)
                endConflictingArrivalLocked(now)
                if (runtime.isJunctionFeedParked) {
                    runtime.isJunctionFeedParked = false
                }
                // The hiker opened the app: a walk an arrival started may now read its junctions in full.
                // Unless they have closed it again since, before that walk began.
                pendingVerification?.takeIf { it.failed }?.let {
                    pendingForegroundChanges.add(ForegroundChange.Retry(it))
                    applyForegroundChangesLocked()
                }
                if (runtime.isOnScreen) runtime.junctionsOnPhoneOnly = false
                junctionSupport.onForegroundedLocked()
                runtime.syncLocationFeed()
                publishFlowsLocked(now)
            }
        }
    }

    override fun onAppBackgrounded() {
        runtime.isAppInForeground = false
        applicationScope.launch {
            mutex.withLock {
                runtime.syncLocationFeed()
                publishFlowsLocked(clock.now().toEpochMilli())
            }
        }
    }

    private suspend fun handleIncomingFix(delivered: LocationFix) {
        // A fix can reach the lock before the coroutine dispatched by a newer map selection.
        applyForegroundChangesLocked()
        // A recording's first fix can be here before the word that it runs.
        if (outings.claim == RecordingClaim.THERE) giveWayLocked(clock.now().toEpochMilli())
        // A fix is proof enough that Location is back on, should the word of it be late.
        if (!locationFeed.isLocationOff.value) locationCameBackLocked(clock.now().toEpochMilli())
        settleEndedWalksLocked(clock.now().toEpochMilli())
        // Date this fix only once an abandoned walk or expired departure has let go of the clock.
        keepClockLocked()
        val now = clock.now().toEpochMilli()
        val fix = clock.placed(delivered)
        phaseSupport.heardLocked(fix)
        endConflictingArrivalLocked(now)
        if (runtime.arrivalConfirmation?.hasGivenUp(clock.monotonicMillis()) == true) endArrivalLocked(now)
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
            runtime.followAnchor = runtime.followAnchor?.interrupted()
            publishFlowsLocked(now)
            return
        }
        val matchedAt = maxOf(fix.timestampEpochMillis, 0L).takeIf { it > 0L } ?: now
        val activeHike = runtime.walkedHike
        val activeProfile = runtime.walkedProfile
        if (runtime.activeRecord != null && activeHike != null && activeProfile != null) {
            processFixForActiveWalkLocked(fix, activeHike, activeProfile, matchedAt, now)
        } else if (runtime.arrivalConfirmation != null) {
            processFixForArrivalLocked(fix, matchedAt, now)
        } else {
            val fgHike = runtime.foregroundHike?.takeIf { foregroundGeneration == hikeRepository.hikeGeneration(it.id) }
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
        val follow = FollowAnchor.advance(runtime.followAnchor, profile, fix)
        runtime.followAnchor = follow.anchor
        val projection = follow.match ?: return
        val onTrail = projection.offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        if (onTrail && hike.autoFollowEnabled && runtime.foregroundHike?.id == hike.id) {
            // A refused ending leaves the walk on its original line after an edit.
            runtime.followMarkerDistanceMeters = projection.distanceAlongRouteMeters.takeIf {
                current.routeRevision == runtime.foregroundRevision
            }
        }
        follow.passedEnds?.let { runtime.junctionAnnouncer?.walkedPast(it) }
        runtime.evaluateOffTrailAndJunctions(projection.distanceAlongRouteMeters, projection.offRouteMeters, now)
        if (!onTrail) {
            runtime.handleOffRouteForActiveWalk(current, now)
        } else {
            val completed = runtime.recordMatchedActiveFix(
                current = current,
                distanceAlongRoute = projection.distanceAlongRouteMeters,
                follow = follow,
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
        val continuing = runtime.pendingStart?.hikeId == hike.id.value
        val follow = FollowAnchor.advance(runtime.followAnchor.takeIf { continuing }, profile, fix)
        runtime.followAnchor = follow.anchor
        val projection = follow.match ?: return
        val onTrail = projection.offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        if (!onTrail) {
            runtime.endedGenerations.remove(hike.id)
            if (runtime.pendingStart?.hikeId == hike.id.value) runtime.pendingStart = null
            return
        }
        if (hike.autoFollowEnabled) {
            runtime.followMarkerDistanceMeters = projection.distanceAlongRouteMeters
        }
        // Another leg is not ground walked: the hiker sets off afresh from there.
        if (follow.leftLegAtMeters != null) runtime.pendingStart = null
        val confirmed = runtime.advancePendingAutoStart(
            hike = hike,
            profile = profile,
            distanceMeters = projection.distanceAlongRouteMeters,
            accuracyMeters = fix.horizontalAccuracyMeters,
            matchedAt = matchedAt,
            passedEnds = follow.passedEnds
        )
        val ready = confirmed != null && restoreOnceLocked() && runtime.canAutoStart(hike)
        if (ready && runtime.location.verifyFinePermission()) {
            activateFollowingWalkLocked(
                record = confirmed,
                hike = hike,
                profile = profile,
                startNotice = TrailWalkStartNotice(hikeId = hike.id, title = hike.displayTitle),
                byHand = false,
                now = now,
                generation = foregroundGeneration
            )
        }
    }

    /** Feeds one fix to the arrival waiting for the hiker to set off, and starts the walk it confirms. */
    private suspend fun processFixForArrivalLocked(fix: LocationFix, matchedAt: Long, now: Long) {
        val confirmation = runtime.arrivalConfirmation
        val hike = runtime.arrivingHike
        val profile = runtime.arrivalProfile
        if (confirmation == null || hike == null || profile == null) return
        val follow = FollowAnchor.advance(runtime.followAnchor.takeIf { confirmation.pending != null }, profile, fix)
        runtime.followAnchor = follow.anchor
        val projection = follow.match
        val along = projection?.takeIf { it.offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS }
            ?.distanceAlongRouteMeters
        // Matched near the last step, a fix can look far from a line that loops back beside it:
        // how far it is from the trail is measured against the whole line.
        val offRoute = projection?.offRouteMeters?.let { near ->
            if (near > TrailArrivalDecision.AWAY_METERS) profile.nearestPoint(fix.coordinate)?.offRouteMeters else near
        }
        // Another leg is not ground walked: the hiker sets off afresh from there.
        val sinceLeg = if (follow.leftLegAtMeters != null) confirmation.copy(pending = null) else confirmation
        val step = sinceLeg.observed(
            distanceAlongMeters = along,
            speedMps = fix.speedMps,
            accuracyMeters = fix.horizontalAccuracyMeters,
            atEpochMillis = matchedAt,
            takenAtElapsedMillis = fix.elapsedRealtimeMillis ?: clock.elapsedRealtimeAt(fix.timestampEpochMillis),
            nowElapsedMillis = clock.monotonicMillis(),
            offRouteMeters = offRoute,
            passedEnds = follow.passedEnds
        )
        when (step) {
            is ArrivalConfirmation.Step.Waiting -> runtime.arrivalConfirmation = step.confirmation
            ArrivalConfirmation.Step.GaveUp -> endArrivalLocked(now)
            is ArrivalConfirmation.Step.Confirmed -> startConfirmedArrivalLocked(step.record, hike, profile, now)
        }
    }

    /**
     * The hiker set off along the trail they arrived at: the walk starts in the service already
     * running for the arrival, so Android is not asked again for a start it may refuse from the
     * background. With OpenHikes off the screen, its junctions are read from what the phone holds
     * until the app is opened.
     */
    private suspend fun startConfirmedArrivalLocked(
        record: TrailWalkRecord,
        hike: Hike,
        profile: RouteProfile,
        now: Long
    ) {
        // The confirming fix may already hold the engine lock when the tracker asks to dismiss.
        if (!runtime.canAutoStart(hike) || !hasArrivalAccess()) {
            endArrivalLocked(now)
            return
        }
        runtime.junctionsOnPhoneOnly = !runtime.isOnScreen
        val activation = activateFollowingWalkLocked(
            record = record,
            hike = hike,
            profile = profile,
            startNotice = TrailWalkStartNotice(hikeId = hike.id, title = hike.displayTitle),
            byHand = false,
            now = now,
            fromArrival = true,
            generation = arrivalGeneration
        )
        if (activation == WalkActivation.NOT_STARTED) runtime.junctionsOnPhoneOnly = false
    }

    /**
     * Starts [record] only once its first checkpoint is on disk, the way pause and resume treat
     * their milestones, so a walk the hiker sees is always one a relaunch can restore. A refused
     * write leaves nothing shown, posted, or running; a foreground service that then cannot start
     * takes the checkpoint back off disk. So does a recording asked for while the checkpoint was
     * being written: it comes first ([OutingOwner]), and the walk never shows. Nor does one whose
     * caller was canceled by then, such as by the closing of the hike's sheet; once the checkpoint
     * is stored, the start is carried through whoever is still there to see it. The start is felt
     * only once the service runs; a start [byHand] that could not happen is felt as refused, while
     * an automatic one the hiker never asked for stays silent, and so does one that gave way to a
     * recording, whose own start is felt. With [fromArrival], the service already runs for an
     * arrival and is not asked for again.
     */
    private suspend fun activateFollowingWalkLocked(
        record: TrailWalkRecord,
        hike: Hike,
        profile: RouteProfile,
        startNotice: TrailWalkStartNotice?,
        byHand: Boolean,
        now: Long,
        generation: Long?,
        fromArrival: Boolean = false
    ): WalkActivation {
        // Keep the generation that supplied the hike, including while its first write is queued.
        runtime.walkGeneration = generation
        if (!storeFirstCheckpointLocked(record, byHand, now, fromArrival, generation)) return WalkActivation.NOT_STARTED
        runtime.adoptWalk(record, hike, profile)
        recordingController.letGoOfUnclaimedWalk()
        runtime.syncWalkPauseReminder(record)
        runtime.startNotice = startNotice
        publishFlowsLocked(now)
        return if (runtime.activeRecord == null) {
            WalkActivation.NOT_STARTED
        } else {
            startFollowingLocked(record, hike, profile, byHand, now, fromArrival)
        }
    }

    private suspend fun startFollowingLocked(
        record: TrailWalkRecord,
        hike: Hike,
        profile: RouteProfile,
        byHand: Boolean,
        now: Long,
        fromArrival: Boolean
    ): WalkActivation {
        runtime.publishLiveUpdate(now)
        val serviceStarted = fromArrival || runtime.location.tryEnsureServiceStarted()
        val registration = if (serviceStarted) runtime.syncLocationFeed() else null
        val started = registration?.isTaken == true
        if (started) {
            runtime.isLocationConfirmed = true
            junctionSupport.syncLocked()
            feelLocked(ActivityHaptic.BEGAN, now)
            if (runtime.location.isLocationOff) phaseSupport.locationWentOffLocked(now, now)
        } else {
            // Also for a start whose screen closed while Android was deciding.
            withContext(NonCancellable) {
                if (outings.mayWalk()) {
                    rollbackFailedActivationLocked(record, hike, profile, registration, byHand, now)
                } else {
                    takeBackLocked(record, now)
                }
            }
        }
        return when {
            started -> WalkActivation.FOLLOWING
            runtime.activeRecord?.hikeId == hike.id.value -> WalkActivation.SERVICE_REFUSED
            // The walk was taken back off disk: for a start by hand, it never began.
            else -> if (byHand) WalkActivation.NOT_STARTED else WalkActivation.SERVICE_REFUSED
        }
    }

    /** Whether [record] is on disk and may begin; if not, nothing of it is left there. */
    private suspend fun storeFirstCheckpointLocked(
        record: TrailWalkRecord,
        byHand: Boolean,
        now: Long,
        fromArrival: Boolean,
        generation: Long?
    ): Boolean {
        clock.hold(HikeClockUse.FOLLOWING)
        // A walk, however it starts, replaces an arrival waiting to be confirmed.
        val arrivalId = if (fromArrival) checkNotNull(runtime.arrivalId) else null
        val checkStart = firstCheckpointCheck(record, arrivalId, byHand)
        val mayCommit = { generation == hikeRepository.hikeGeneration(HikeId(record.hikeId)) && checkStart() }
        val wasArriving = runtime.arrivingHike != null
        if (wasArriving) clearArrivalLocked()
        // Stays null when the start is canceled during the write. Cut off early, the write leaves nothing on
        // disk; cut off late, it has stored the walk and only the word of it is lost. It is not shielded from
        // that: behind another write it would still put a walk on disk that the hiker has long taken back,
        // for the next launch to follow should the process end before it is off again.
        var isStored: Boolean? = null
        try {
            isStored = runtime.persistMilestone(record, now, mayCommit)
        } finally {
            if (isStored == null) withContext(NonCancellable) { takeBackLocked(record, now) }
        }
        val mayBegin = isStored == true &&
            outings.mayWalk() &&
            generation == hikeRepository.hikeGeneration(HikeId(record.hikeId))
        if (isStored == false) {
            letGoOfUnstoredWalkLocked(wasArriving, now)
            if (byHand) runtime.signal(ActivityHaptic.FAILED)
            publishFlowsLocked(now)
        } else if (!mayBegin) {
            withContext(NonCancellable) { takeBackLocked(record, now) }
        }
        return mayBegin
    }

    /**
     * The last decision inside the checkpoint transaction. Before this point even a crash must
     * leave no recoverable walk. After it, access changes belong to an already approved walk.
     */
    private fun firstCheckpointCheck(record: TrailWalkRecord, arrivalId: String?, byHand: Boolean): () -> Boolean = {
        val hikeId = record.hikeId
        when {
            hasConflictingEdit(hikeId, record.routeRevision) -> false
            !byHand && hasPendingSelection(hikeId, arrivalId != null) -> false
            arrivalId == null -> true
            conflictsWithVisit(HikeId(hikeId), record.routeRevision) -> false
            else -> outings.mayWalk() &&
                hasArrivalAccess() &&
                eligibleArrival.compareAndSet(arrivalId, null)
        }
    }

    /** Nothing is left of the walk [record] began, on disk or running; see [TrailWalkRuntimeState.takeBack]. */
    private suspend fun takeBackLocked(record: TrailWalkRecord, now: Long) {
        runtime.takeBack(record)
        publishFlowsLocked(now)
    }

    /** The store refused a start: lets go of the clock, and of the service and GPS an arrival had running for it. */
    private fun letGoOfUnstoredWalkLocked(wasArriving: Boolean, now: Long) {
        if (wasArriving) {
            notificationController.endFollowing()
            runtime.location.letGoOfService()
            runtime.syncLocationFeed()
        }
        publishFlowsLocked(now)
    }

    private suspend fun rollbackFailedActivationLocked(
        record: TrailWalkRecord,
        hike: Hike,
        profile: RouteProfile,
        registration: LocationRegistrationResult?,
        byHand: Boolean,
        now: Long
    ) {
        runtime.location.recordPermissionIssueFrom(registration)
        if (hikeRepository.saveWalkInProgress(hike.id, null).isSuccess) {
            runtime.clearActiveWalkState()
            hikeReminderController.walkDidResumeOrEnd()
            hikeReminderController.walkDidStopFollowing()
            notificationController.endFollowing()
            runtime.location.letGoOfService()
            runtime.syncLocationFeed()
            publishFlowsLocked(now)
        } else {
            // The first checkpoint can't be taken back, so a relaunch would restore this walk. Keep
            // it, paused like a restored walk whose service can't start, rather than report that it
            // never began.
            runtime.location.letGoOfService()
            recoverySupport.pauseWalkWithoutServiceLocked(record, hike, profile, now)
        }
        if (byHand) feelLocked(ActivityHaptic.FAILED, now)
    }

    /** A walk not heard from for as long as one is left abandoned after ends as that, and does not go on. */
    private suspend fun locationCameBackLocked(now: Long) {
        val waiting = runtime.activeRecord?.takeIf { runtime.isLocationOff } ?: return
        if (now - waiting.lastActivityAtEpochMillis > TrailWalkPolicy.ABANDON_AFTER_MILLIS) {
            runtime.finishWalk(TrailWalkEndReason.ABANDONED, now)
            junctionSupport.cancelLocked()
            publishFlowsLocked(now)
        } else {
            phaseSupport.locationCameBackLocked(now)
        }
    }

    /** Ends a walk left abandoned, and asks the store once more to write down one that gave way. */
    private suspend fun settleEndedWalksLocked(nowEpochMillis: Long) {
        runtime.writeOwedEnding()
        val current = currentWalkLocked() ?: return
        if (current.isAbandoned(nowEpochMillis)) {
            runtime.finishWalk(TrailWalkEndReason.ABANDONED, nowEpochMillis)
            junctionSupport.cancelLocked()
            // Said at once: a start that found it can be canceled before it says anything itself.
            publishFlowsLocked(nowEpochMillis)
        }
    }

    /**
     * Ends the walk under way for a recording that is there: one that began while the walk did, or
     * was started without the question whether to end the walk.
     */
    private suspend fun giveWayLocked(nowEpochMillis: Long) {
        if (currentWalkLocked() == null) return
        junctionSupport.cancelLocked()
        runtime.giveWayToRecording(nowEpochMillis)
    }

    // A selection can arrive while the first write holds the lock. A manual Start belongs
    // to the tap, but an automatic departure still needs the trail that supplied its fixes.
    private fun hasPendingSelection(hikeId: String, fromArrival: Boolean): Boolean {
        var resumingOther = false
        val conflict = pendingForegroundChanges.any { change ->
            when (change) {
                is ForegroundChange.Select -> {
                    resumingOther = false
                    !fromArrival || change.hikeId.value != hikeId
                }
                is ForegroundChange.Attach -> {
                    val other = change.hike.id.value != hikeId
                    if (other && !change.wasInForeground) resumingOther = true
                    other && (!fromArrival || (change.wasInForeground && runtime.isAppInForeground))
                }
                is ForegroundChange.Detach -> !fromArrival && change.hikeId.value == hikeId
                else -> false
            }
        }
        return conflict || (resumingOther && runtime.isAppInForeground)
    }

    private fun hasConflictingEdit(hikeId: String, revision: String?): Boolean =
        pendingForegroundChanges.any { change ->
            change is ForegroundChange.Edited &&
                change.hikeId.value == hikeId &&
                change.revision != revision &&
                !hikeRepository.isRouteSuperseded(change.hikeId, change.revision)
        }

    private suspend fun resolveHikeLocked(hikeId: HikeId, generation: Long?, retry: Boolean = true): Hike? {
        // The portable write can precede both the detail's next profile and the editor's
        // notification. Start confirms the stored line even when a preview is attached.
        if (generation != hikeRepository.hikeGeneration(hikeId)) return null
        val read = hikeRepository.readTrailForWalk(hikeId)
        // Start can hold this lock while a save commits. Drain that edit before trusting
        // the read. Try once more on the new line, refusing a continually changing one.
        val line = read.getOrNull()
        val revision = line?.let(::revisionOf)
        val expired = revision != null && hikeRepository.isRouteSuperseded(hikeId, revision)
        return when {
            generation != hikeRepository.hikeGeneration(hikeId) -> null
            expired || hasConflictingEdit(hikeId.value, revision) -> {
                withContext(NonCancellable) { applyForegroundChangesLocked() }
                if (retry) resolveHikeLocked(hikeId, generation, retry = false) else null
            }
            else -> acceptStartReadLocked(hikeId, read, generation)
        }
    }

    private suspend fun acceptStartReadLocked(hikeId: HikeId, read: Result<Hike?>, generation: Long?): Hike? {
        val stored = read.getOrNull()
        val waiting = pendingVerification?.attachment?.takeIf { it.hike.id == hikeId }
        val preview = runtime.foregroundHike?.takeIf { it.id == hikeId }
        val prepared = runtime.foregroundProfile?.takeIf { preview != null && preview.route == stored?.route }
        val updated = preview != null && (generation != foregroundGeneration || prepared == null)
        if (read.isSuccess && (updated || hikeId in editedRevisions)) confirmLineLocked(hikeId, stored)
        // The detail can already have a new name. Only a matching generation can supply
        // metadata, but the measured profile depends solely on the coordinates.
        val current = preview?.takeIf { !updated && stored?.isRecording == it.isRecording } ?: stored
        val hike = current?.let(choices::applyTo)
        if ((waiting != null || updated) && hike != null) {
            cancelVerificationLocked(hikeId)
            attachLocked(hike, prepared ?: waiting?.profileFor(hike) ?: RouteProfile.from(hike.route), generation)
        }
        return hike
    }

    private fun resolveProfileLocked(hike: Hike): RouteProfile =
        runtime.foregroundProfile?.takeIf { runtime.foregroundHike?.route == hike.route }
            ?: RouteProfile.from(hike.route)

    /** Numbers [haptic] for the phone to feel once, and publishes it. */
    private fun feelLocked(haptic: ActivityHaptic, now: Long) {
        runtime.signal(haptic)
        publishFlowsLocked(now)
    }

    /**
     * Keeps the hike clock running as it is while a walk is under way, or while fixes add up to one
     * that may start: a wall clock changed meanwhile would put them out of order. Lets it go after.
     */
    private fun keepClockLocked() {
        // Check on the held clock. Once released, a wall clock correction could revive old matches.
        // The recorder can reanchor the clock even if opening its journal then fails, before a
        // recording claim is published. Matches from different clock bases cannot form one walk.
        val changedClock = departureEpochAtBootMillis?.let { it != clock.epochMillisAt(0L) } == true
        if (changedClock || runtime.pendingStart?.isExpired(clock.nowEpochMillis()) == true) {
            runtime.pendingStart = null
        }
        val isWalking = runtime.activeRecord != null
        val maySetOff = !isWalking && (runtime.pendingStart != null || runtime.arrivingHike != null)
        if (isWalking) clock.hold(HikeClockUse.FOLLOWING) else clock.release(HikeClockUse.FOLLOWING)
        if (maySetOff) clock.hold(HikeClockUse.SETTING_OFF) else clock.release(HikeClockUse.SETTING_OFF)
        departureEpochAtBootMillis = runtime.pendingStart?.let { departureEpochAtBootMillis ?: clock.epochMillisAt(0L) }
    }

    private fun publishFlowsLocked(nowEpochMillis: Long) {
        // Deletion can overtake a suspended checkpoint or fix while its callback waits for this lock.
        if (runtime.isDeletedWalk()) {
            runtime.letGoOfWalk()
            junctionSupport.cancelLocked()
        }
        keepClockLocked()
        val session = runtime.currentSessionState()
        if (session.isWalkActive && session.usesPhoneDataOnly && !runtime.isOnScreen) widgetMapsOnPhone = true
        sessionStateFlow.value = session
        progressStateFlow.value = runtime.currentProgressState(nowEpochMillis)
    }
}

/** Stores a hike's Follow This Trail: false when storage fails, while cancellation still propagates. */
private suspend fun HikeRepository.trySetAutoFollowEnabled(
    hikeId: HikeId,
    enabled: Boolean,
    generation: Long?
): Boolean = try {
    setAutoFollowEnabled(hikeId, enabled, generation).isSuccess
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

/** Each attempt has its own identity, even when retrying the very same attachment. */
private class Verification(val attachment: ForegroundChange.Attach, val retry: Boolean) {
    // Set under the engine lock only after the result is applied. A foreground event must
    // leave an in-flight first attempt and its one timed retry intact.
    var failed = false
}

private const val ATTACH_RETRY_MILLIS = 5_000L

/** A hike screen opening, closing or saving an edit; see `DefaultTrailWalkController.pendingForegroundChanges`. */
private sealed interface ForegroundChange {
    data class Select(val hikeId: HikeId) : ForegroundChange

    data class Attach(val hike: Hike, val profile: RouteProfile, val generation: Long?, val wasInForeground: Boolean) :
        ForegroundChange

    data class Retry(val request: Verification) : ForegroundChange

    data class Checked(val request: Verification, val saved: Result<Attach?>, val generation: Long?) : ForegroundChange

    data class Detach(val hikeId: HikeId) : ForegroundChange

    class Edited(val hikeId: HikeId, route: List<RouteCoordinate>) : ForegroundChange {
        val revision by lazy { TrailWalkRecord.routeRevision(route) }
    }
}

/** How [DefaultTrailWalkController]'s start of a walk ended. */
private enum class WalkActivation {
    FOLLOWING,

    /** The service could not start: the walk was taken back, or kept paused when it could not be. */
    SERVICE_REFUSED,
    NOT_STARTED
}
