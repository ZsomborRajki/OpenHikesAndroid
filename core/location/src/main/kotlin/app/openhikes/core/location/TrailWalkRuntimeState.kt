package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.ArrivalConfirmation
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.FollowAnchor
import app.openhikes.core.model.FollowStep
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderPolicy
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.JunctionAnnouncer
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.PassedEnds
import app.openhikes.core.model.PendingWalkStart
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteProjection
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.WalkDusk
import app.openhikes.core.model.WalkTimeLeft
import app.openhikes.core.model.WalkTimeLeftMark
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Internal mutable state and pure fix-processing support owned under [DefaultTrailWalkController]'s
 * mutex so each fix is evaluated sequentially without overlapping writes or races.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class TrailWalkRuntimeState(
    private val clock: HikeClock,
    private val hikeRepository: HikeRepository,
    private val weatherRepository: WeatherRepository,
    locationFeed: LocationFeed,
    private val notificationController: LiveUpdateNotificationController,
    private val outings: OutingOwner,
    private val hikeReminderController: HikeReminderController,
    private val junctionVoice: JunctionVoice,
    /**
     * Told of every walk the store kept, whatever closed it, once it is kept: the rating prompt
     * reads a walk that reached its trail's end there. See [app.openhikes.core.common.walkWasKept].
     */
    private val walkWasKept: (HikeWalk) -> Unit
) {
    private data class PendingJunctionCueTarget(
        val junctionIndex: Int,
        val junctionDistanceMeters: Double,
        val direction: TrailWalkDirection
    )

    /** See [owe]. Its checkpoint is still on disk, so no other walk begins, which could write over it. */
    private var owedEnding: OwedEnding? = null

    var walkGeneration: Long? = null
    var activeRecord: TrailWalkRecord? = null
    var walkedHike: Hike? = null

    /** What the walked trail is called now, which [walkedHike]'s own copy may not know. */
    var walkedTitle: String = ""
    var walkedProfile: RouteProfile? = null
    var foregroundHike: Hike? = null
    var foregroundRevision: String? = null
    var foregroundProfile: RouteProfile? = null
    var pendingStart: PendingWalkStart? = null

    /** See [TrailWalkSessionState.isLocationConfirmed]. */
    var isLocationConfirmed: Boolean = false

    /** See [TrailWalkSessionState.isLocationOff]. Kept in memory only: a relaunch finds the walk paused. */
    var isLocationOff: Boolean = false

    /** [LocationFix.locationOffAtElapsedMillis] of the last fix heard. */
    var heardLocationOffAtMillis: Long? = null

    /**
     * Where the last fix matched along the line being followed. It belongs to the walk under way, or
     * before one to the [pendingStart] or [arrivalConfirmation] progress that may become it, and
     * lasts no longer: without either, the next fix is matched afresh.
     */
    var followAnchor: FollowAnchor? = null

    /** The armed trail an arrival noticed with OpenHikes closed waits at; see [ArrivalConfirmation]. */
    var arrivingHike: Hike? = null
    var arrivalId: String? = null
    var arrivalProfile: RouteProfile? = null
    var arrivalConfirmation: ArrivalConfirmation? = null

    /**
     * The walk was started by an arrival with OpenHikes closed, or brought back without a screen
     * after its process ended: its junctions are read only from what the phone holds until the app
     * next comes to the front, so no request leaves the phone the hiker did not open the app for.
     */
    var junctionsOnPhoneOnly: Boolean = false

    /**
     * Whether OpenHikes is on screen. An open trail screen watches GPS for its walk to start only
     * then: with *Allow all the time* granted for Background Trail Tracking, a screen left open
     * behind Home would otherwise keep GPS on for as long as the process lives.
     *
     * This and [hasBeenOnScreen] are set as the screen comes and goes, outside the controller's lock:
     * [TrailWalkController.keepsPositionOnPhone] must not wait for a lock a fix is holding.
     */
    @Volatile
    var isAppInForeground: Boolean = true

    /** Whether this process has had a screen: one Android started for a background location delivery has not. */
    @Volatile
    var hasBeenOnScreen: Boolean = false

    val isOnScreen: Boolean
        get() = hasBeenOnScreen && isAppInForeground

    /** See [TrailWalkSessionState.usesPhoneDataOnly]. */
    private val usesPhoneDataOnly: Boolean
        get() = if (activeRecord == null) !isOnScreen else junctionsOnPhoneOnly || !hasBeenOnScreen

    // A restored copy can have the same ID and line before the deletion callback reaches us.
    // A null generation is meaningful for repositories that do not track generations.
    val endedGenerations: MutableMap<HikeId, Long?> = HashMap()
    var junctionAnnouncer: JunctionAnnouncer? = null
    var junctionCoverage: TrailJunctionCoverage = TrailJunctionCoverage.UNKNOWN
    var suppressAsyncOffTrailCallback: Boolean = false

    @Volatile
    var suppressSpeechStatusCollect: Boolean = false
    var isJunctionFeedParked: Boolean = false
    var lastPersistedAtMillis: Long? = null
    var lastPersistedRecord: TrailWalkRecord? = null
    var isJunctionWarningsEnabled: Boolean = false
    var distanceUnit: DistanceUnit = DistanceUnit.METRIC
    val location = TrailWalkLocationSupport(locationFeed, outings, hikeReminderController)
    var startNotice: TrailWalkStartNotice? = null
    var offTrailQuestion: OffTrailQuestion? = null
    var lastEndedWalk: HikeWalk? = null
    var lastJunctionCue: app.openhikes.core.model.JunctionCue? = null
    private var activeCueTarget: PendingJunctionCueTarget? = null
    var followMarkerDistanceMeters: Double? = null
    var lastIsOnRoute: Boolean = true
    var hapticCue: ActivityHapticCue? = null
        private set

    inline fun callVoice(block: () -> Unit) {
        suppressSpeechStatusCollect = true
        try {
            block()
        } finally {
            suppressSpeechStatusCollect = false
        }
    }

    fun clearPendingJunctionCueTarget() {
        activeCueTarget = null
    }

    /**
     * Points a queued cue's target at its junction in [announcer], read again over more of the
     * graph. A junction the new read dropped gets no index, so the next fix finds it passed and
     * drops the queued cue rather than letting it play late.
     */
    fun retargetPendingJunctionCue(announcer: JunctionAnnouncer) {
        val target = activeCueTarget ?: return
        activeCueTarget = target.copy(
            junctionIndex = announcer.indexOfJunctionAt(target.junctionDistanceMeters) ?: NO_JUNCTION_INDEX
        )
    }

    fun canAutoStart(hike: Hike): Boolean = activeRecord == null &&
        owedEnding == null &&
        outings.mayWalk() &&
        !hike.isRecording &&
        hike.autoFollowEnabled &&
        (hike.id !in endedGenerations || endedGenerations[hike.id] != hikeRepository.hikeGeneration(hike.id))

    fun canStartByHand(hike: Hike): Boolean = activeRecord == null &&
        owedEnding == null &&
        outings.mayWalk() &&
        !hike.isRecording

    fun currentSessionState(): TrailWalkSessionState {
        val record = activeRecord
        return TrailWalkSessionState(
            walkedHikeId = record?.let { HikeId(it.hikeId) },
            walkedHikeTitle = walkedTitle,
            phase = record?.phase,
            walkStartedAtEpochMillis = record?.startedAtEpochMillis,
            walkId = record?.durableWalkId,
            startNotice = startNotice,
            offTrailQuestion = offTrailQuestion,
            lastEndedWalk = lastEndedWalk,
            isJunctionWarningsEnabled = isJunctionWarningsEnabled,
            isJunctionWarningsOffered = record != null,
            lastJunctionCue = lastJunctionCue,
            permissionIssue = location.permissionIssue,
            junctionSpeechStatus = junctionVoice.speechStatus.value,
            junctionCoverage = junctionCoverage,
            hapticCue = hapticCue,
            usesPhoneDataOnly = usesPhoneDataOnly,
            arrivingTrail = arrivingHike?.let {
                ArrivingTrail(hikeId = it.id, title = it.displayTitle, arrivalId = arrivalId.orEmpty())
            },
            isLocationConfirmed = isLocationConfirmed,
            isLocationOff = isLocationOff
        )
    }

    /** Forgets the arrival waiting for the hiker to set off; the caller decides about the service. */
    fun clearArrival() {
        arrivingHike = null
        arrivalId = null
        arrivalProfile = null
        arrivalConfirmation = null
    }

    /** Shows that the hiker is near [arrivingHike] and following starts when they set off. */
    fun publishArrivalUpdate() {
        val hike = arrivingHike ?: return
        val currentArrivalId = arrivalId?.takeIf { it.isNotBlank() } ?: return
        notificationController.onFollowingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = "arrival-${hike.id.value}-$currentArrivalId",
                title = hike.displayTitle,
                runState = LiveUpdateRunState.NEAR_TRAIL,
                distanceMeters = 0.0,
                hikeId = hike.id.value,
                actionTarget = LiveUpdateActionTarget.Arrival(hike.id, currentArrivalId)
            )
        )
    }

    /** Numbers a confirmed change for the phone to feel once; the next publish carries it. */
    fun signal(haptic: ActivityHaptic) {
        hapticCue = ActivityHapticCue(serial = (hapticCue?.serial ?: 0L) + 1L, haptic = haptic)
    }

    fun currentProgressState(nowEpochMillis: Long): TrailWalkProgressState {
        val record = activeRecord
        val profile = walkedProfile
        val position = record?.lastFollowedDistanceMeters
        val metersLeft = record?.let { metersLeftOf(it) } ?: 0.0
        val secondsLeft = if (record != null && profile != null && position != null) {
            WalkTimeLeft.seconds(profile, position, record.coverage, record.activeSeconds(nowEpochMillis))
        } else {
            null
        }
        val mark = if (secondsLeft != null && record != null && profile != null) {
            val pos = position ?: 0.0
            val midway = WalkTimeLeft.midwayAhead(pos, record.coverage, profile.totalDistanceMeters)
            profile.coordinateAt(midway)?.let { coord ->
                WalkTimeLeftMark(HikeId(record.hikeId), coord, secondsLeft)
            }
        } else {
            null
        }
        return TrailWalkProgressState(
            hikeId = record?.let { HikeId(it.hikeId) },
            coveredFraction = record?.coveredFraction ?: 0.0,
            metersLeft = metersLeft,
            secondsLeft = secondsLeft,
            ascentLeftMeters = ascentLeftMeters(record, profile, position),
            timeLeftMark = mark,
            lastMatchedDistanceMeters = position,
            isOnRoute = lastIsOnRoute,
            followMarkerHikeId = followMarkerDistanceMeters?.let { foregroundHike?.id },
            followMarkerRouteRevision = followMarkerDistanceMeters?.let { foregroundRevision },
            followMarkerDistanceMeters = followMarkerDistanceMeters,
            direction = record?.coverage?.direction,
            routeRevision = record?.routeRevision
        )
    }

    /**
     * A way ahead with heights but no climb on it measures zero, which the widget states as nothing
     * left to climb; only a route with no heights, or a walk not yet placed on it, leaves it unknown.
     */
    private fun ascentLeftMeters(record: TrailWalkRecord?, profile: RouteProfile?, position: Double?): Double? {
        val measured = profile?.takeIf { it.samples.isNotEmpty() }
        if (record == null || position == null || measured == null) return null
        return WalkTimeLeft.climbAhead(measured, position, record.coverage)?.gainMeters ?: 0.0
    }

    fun syncLocationFeed(): LocationRegistrationResult? = location.syncLocationFeed(this)

    /**
     * Since when nobody saw [record] being followed, given that Location went off
     * [locationOffAtMillis] by elapsed realtime, or `null` when a fix has been heard since, or a
     * pause has left that time out already.
     */
    fun unseenSinceMillis(record: TrailWalkRecord, locationOffAtMillis: Long?): Long? = locationOffAtMillis
        ?.takeIf { it != heardLocationOffAtMillis && record.phase == TrailWalkPhase.FOLLOWING }
        ?.let(clock::epochMillisAt)
        ?.takeIf { it >= record.phaseChangedAtEpochMillis }
        ?.let { maxOf(it, record.lastStoredAtEpochMillis) }

    fun needsPausedWatchLocation(): Boolean = location.needsPausedWatchLocation(this)

    fun publishLiveUpdate(nowEpochMillis: Long) {
        val record = activeRecord ?: return
        val progress = currentProgressState(nowEpochMillis)
        val runState = when {
            isLocationOff -> LiveUpdateRunState.LOCATION_OFF
            record.phase == TrailWalkPhase.PAUSED -> LiveUpdateRunState.PAUSED
            else -> LiveUpdateRunState.FOLLOWING
        }
        val payload = LiveUpdatePayload(
            kind = LiveUpdateKind.FOLLOWING,
            sessionId = record.durableWalkId,
            title = walkedTitle,
            runState = runState,
            distanceMeters = progress.metersLeft,
            timerStartEpochMillis = if (record.phase == TrailWalkPhase.FOLLOWING) {
                clock.toWallClock(nowEpochMillis - (record.activeSeconds(nowEpochMillis) * MILLIS_PER_SECOND).toLong())
            } else {
                null
            },
            isOnRoute = lastIsOnRoute,
            progressPercent = (record.coveredFraction * PERCENT_SCALE).roundToInt().coerceIn(0, MAX_PERCENT),
            remainingSeconds = progress.secondsLeft,
            hikeId = record.hikeId,
            actionTarget = LiveUpdateActionTarget.Walk(
                hikeId = HikeId(record.hikeId),
                startedAtEpochMillis = record.startedAtEpochMillis,
                walkId = record.durableWalkId
            )
        )
        notificationController.onFollowingUpdate(payload)
    }

    fun adoptWalk(record: TrailWalkRecord, hike: Hike, profile: RouteProfile?) {
        hikeReminderController.restoreWalkWarnings(record.warnings)
        activeRecord = if (record.routeRevision == null && hike.route.isNotEmpty()) {
            record.stampedAlong(hike.route)
        } else {
            record
        }
        walkedHike = hike
        walkedTitle = hike.displayTitle
        walkedProfile = profile ?: RouteProfile.from(hike.route)
        // A walk that grew out of the matches so far goes on from them. One restored at launch has
        // only its last match, and one started by hand none.
        followAnchor = followAnchor?.takeIf { it.distanceMeters == record.lastFollowedDistanceMeters }
            ?: record.lastFollowedDistanceMeters?.let { FollowAnchor.restored(it, record.coverage.direction) }
        endedGenerations.remove(hike.id)
        pendingStart = null
        isLocationConfirmed = false
        isLocationOff = false
        lastEndedWalk = null
        offTrailQuestion = null
        lastJunctionCue = null
        activeCueTarget = null
        isJunctionFeedParked = false
        lastIsOnRoute = true
        callVoice { junctionVoice.stopSpeaking() }
    }

    fun syncWalkPauseReminder(record: TrailWalkRecord) {
        if (record.phase == TrailWalkPhase.PAUSED) {
            offTrailQuestion = null
            hikeReminderController.walkDidPause(
                hikeId = HikeId(record.hikeId),
                trailTitle = walkedTitle,
                anchorDistanceMeters = record.lastFollowedDistanceMeters ?: record.coverage.furthestDistanceMeters,
                pausedAtEpochMillis = record.phaseChangedAtEpochMillis,
                walk = LiveUpdateActionTarget.Walk(
                    hikeId = HikeId(record.hikeId),
                    startedAtEpochMillis = record.startedAtEpochMillis,
                    walkId = record.durableWalkId
                )
            )
        } else {
            hikeReminderController.walkDidResumeOrEnd()
        }
    }

    suspend fun finishWalk(
        reason: TrailWalkEndReason,
        nowEpochMillis: Long,
        endsAtLastActivity: Boolean = reason == TrailWalkEndReason.ABANDONED
    ): TrailWalkEnd {
        val current = activeRecord ?: return TrailWalkEnd.Discarded
        val closing = asLastSeen(current)
        val endedAt = if (endsAtLastActivity) {
            min(closing.lastActivityAtEpochMillis, nowEpochMillis)
        } else {
            nowEpochMillis
        }
        val result = hikeRepository.storeEnding(closing, endedAt, reason, walkGeneration)
        val end = if (isDeletedWalk()) {
            letGoOfWalk()
            TrailWalkEnd.Stale
        } else if (result.isFailure) {
            if (reason == TrailWalkEndReason.ABANDONED) {
                // Even the fix that revealed the gap must never become this walk's next match.
                owedEnding = OwedEnding(closing, endedAt, reason, walkGeneration)
                letGoOfWalk()
            } else {
                lastPersistedAtMillis = null
            }
            TrailWalkEnd.Refused
        } else {
            val saved = result.getOrNull()
            val endedId = HikeId(closing.hikeId)
            if (reason != TrailWalkEndReason.ABANDONED) {
                endedGenerations[endedId] = walkGeneration
            }
            if (saved != null && reason != TrailWalkEndReason.ABANDONED) {
                lastEndedWalk = saved
            }
            letGoOfWalk()
            if (saved != null) TrailWalkEnd.Kept(saved) else TrailWalkEnd.Discarded
        }
        endHaptic(reason, end)?.let(::signal)
        if (end is TrailWalkEnd.Kept) walkWasKept(end.walk)
        return end
    }

    /** [record] with the time since Location went off left out, which was not seen to be walked. */
    private fun asLastSeen(record: TrailWalkRecord): TrailWalkRecord =
        unseenSinceMillis(record, location.locationOffAtMillis)?.let(record::pausedAt) ?: record

    fun isDeletedWalk(): Boolean = activeRecord?.let {
        walkGeneration != hikeRepository.hikeGeneration(HikeId(it.hikeId))
    } == true

    /** Nothing of the walk is shown, reminded of, or kept running any more. */
    fun letGoOfWalk() {
        clearActiveWalkState()
        hikeReminderController.walkDidResumeOrEnd()
        hikeReminderController.walkDidStopFollowing()
        notificationController.endFollowing()
        location.letGoOfService()
        syncLocationFeed()
    }

    /**
     * Ends the active walk for a recording that takes over from it, at its last match on the route,
     * building what it covered into a [RecordingSeed] from that same record. A trail redrawn since
     * the walk began measures other distances, so nothing is carried along it.
     */
    suspend fun handOffToRecording(nowEpochMillis: Long): TrailWalkHandOff {
        val record = activeRecord
        val hike = walkedHike?.takeIf { record != null && it.id.value == record.hikeId && it.route.isNotEmpty() }
        val seed = if (record != null && hike != null && record.isAlong(hike.route)) {
            RecordingSeed.carrying(record, along = walkedProfile ?: RouteProfile.from(hike.route))
                ?.copy(clockMark = clock.mark())
        } else {
            null
        }
        val end = finishWalk(TrailWalkEndReason.ENDED, nowEpochMillis, endsAtLastActivity = true)
        val carried = seed.takeIf { end !is TrailWalkEnd.Refused && end !is TrailWalkEnd.Stale }
        return TrailWalkHandOff(end = end, seed = carried)
    }

    /**
     * Ends the active walk for a recording that began without asking about it: as *Record Instead*
     * does, at its last match and into its trail's History if it covered enough to keep. It is
     * neither felt nor followed by the walk's summary, since the hiker is setting off with the
     * recording and never asked for the walk to end.
     */
    suspend fun giveWayToRecording(nowEpochMillis: Long) {
        val closing = activeRecord?.let(::asLastSeen) ?: return
        endedGenerations[HikeId(closing.hikeId)] = walkGeneration
        owe(closing, endedAtEpochMillis = min(closing.lastActivityAtEpochMillis, nowEpochMillis))
    }

    /**
     * Takes [record] back, whose first checkpoint is on disk or may be: a recording was asked for
     * meanwhile ([OutingOwner]), or the start was canceled. It never began, so the ground that led to
     * its start is not kept either.
     */
    suspend fun takeBack(record: TrailWalkRecord) =
        owe(record.copy(coverage = TrailWalkCoverage()), endedAtEpochMillis = record.startedAtEpochMillis)

    /**
     * The walk is over at once, whatever the store answers: from here on it is not shown, hears no
     * fix, reads no junction, and cannot come back once the recording is over. A store that refuses
     * to write that down, as on a full phone, is asked again by [writeOwedEnding].
     */
    private suspend fun owe(record: TrailWalkRecord, endedAtEpochMillis: Long) {
        owedEnding = OwedEnding(record, endedAtEpochMillis, TrailWalkEndReason.ENDED, walkGeneration)
        letGoOfWalk()
        writeOwedEnding()
    }

    fun owesEndingOf(record: TrailWalkRecord): Boolean = owedEnding?.record?.durableWalkId == record.durableWalkId

    suspend fun writeOwedEnding() {
        val owed = owedEnding ?: return
        val result = hikeRepository.storeEnding(owed.record, owed.endedAtEpochMillis, owed.reason, owed.generation)
        result.onSuccess { kept ->
            owedEnding = null
            kept?.let(walkWasKept)
        }
    }

    fun clearActiveWalkState() {
        activeRecord = null
        walkGeneration = null
        isLocationConfirmed = false
        isLocationOff = false
        walkedHike = null
        walkedTitle = ""
        walkedProfile = null
        followAnchor = null
        lastPersistedAtMillis = null
        lastPersistedRecord = null
        startNotice = null
        offTrailQuestion = null
        junctionAnnouncer = null
        isJunctionFeedParked = false
        lastJunctionCue = null
        activeCueTarget = null
        lastIsOnRoute = true
        junctionsOnPhoneOnly = false
        callVoice {
            junctionVoice.stopSpeaking()
            junctionVoice.release()
        }
    }

    /** Re-read under the walk mutex. A change queued by an earlier walk cannot reach this one. */
    suspend fun persistWarningChange() {
        val record = activeRecord ?: return
        val warnings = hikeReminderController.deliveredWalkWarnings.value
        if (warnings == record.warnings) return
        val updated = record.copy(warnings = warnings)
        activeRecord = updated
        persistMilestone(updated, clock.now().toEpochMilli())
    }

    suspend fun persistMilestone(record: TrailWalkRecord, now: Long, mayCommit: (() -> Boolean)? = null): Boolean {
        val marked = record.copy(clockMark = clock.mark())
        val stored = if (mayCommit == null) {
            hikeRepository.updateWalkInProgress(marked, walkGeneration)
        } else {
            hikeRepository.saveWalkInProgress(HikeId(record.hikeId), marked, mayCommit)
        }
        if (stored.isFailure || isDeletedWalk()) return false
        lastPersistedAtMillis = now
        lastPersistedRecord = record
        return true
    }

    suspend fun persistIfDue(record: TrailWalkRecord, nowEpochMillis: Long) {
        if (lastPersistedRecord == record) return
        val last = lastPersistedAtMillis
        val due = last == null || (nowEpochMillis - last) >= TrailWalkPolicy.PERSIST_INTERVAL_MILLIS
        if (due) {
            persistMilestone(record, nowEpochMillis)
        }
    }

    fun evaluateOffTrailAndJunctions(match: RouteProjection, passedEnds: PassedEnds?, nowEpochMillis: Long) {
        val offRouteMeters = match.offRouteMeters
        val record = activeRecord ?: return
        if (record.phase != TrailWalkPhase.FOLLOWING) return
        val onTrail = offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        lastIsOnRoute = onTrail
        val questionUpdate = try {
            suppressAsyncOffTrailCallback = true
            hikeReminderController.walkObservedOffTrail(
                offRouteMeters = offRouteMeters,
                hikeId = HikeId(record.hikeId),
                trailTitle = walkedTitle,
                atEpochMillis = nowEpochMillis
            )
        } finally {
            suppressAsyncOffTrailCallback = false
        }
        when (questionUpdate) {
            true -> offTrailQuestion = record.offTrailQuestion(walkedTitle)
            false -> offTrailQuestion = null
            null -> Unit
        }
        passedEnds?.let { junctionAnnouncer?.walkedPast(it) }
        evaluateJunctionCue(match.distanceAlongRouteMeters, offRouteMeters, onTrail)
    }

    private fun evaluateJunctionCue(distanceAlongRoute: Double, offRouteMeters: Double, onTrail: Boolean) {
        if (!isJunctionWarningsEnabled || isJunctionFeedParked) return
        if (offRouteMeters > HikeReminderPolicy.PARK_JUNCTION_FEED_METERS) {
            isJunctionFeedParked = true
            junctionAnnouncer?.forgetPosition()
            activeCueTarget = null
            callVoice { junctionVoice.dropPendingCues() }
        } else {
            junctionAnnouncer?.let { announcer ->
                val cue = announcer.advance(distanceAlongRoute, onTrail)
                if (cue != null) {
                    val direction = announcer.direction
                    val junction = announcer.junctions.getOrNull(cue.junctionIndex)
                    activeCueTarget = if (direction != null && junction != null) {
                        PendingJunctionCueTarget(cue.junctionIndex, junction.distanceMeters, direction)
                    } else {
                        null
                    }
                    lastJunctionCue = cue
                    callVoice { junctionVoice.speak(JunctionSpeechPrompt.Cue(cue, distanceUnit)) }
                } else {
                    val target = activeCueTarget
                    val passed = target != null &&
                        announcer.hasPassed(
                            junctionIndex = target.junctionIndex,
                            queuedDirection = target.direction,
                            distanceMeters = distanceAlongRoute
                        )
                    if (passed) {
                        activeCueTarget = null
                        callVoice { junctionVoice.dropPendingCues() }
                    }
                }
            }
        }
    }

    suspend fun handleOffRouteForActiveWalk(current: TrailWalkRecord, nowEpochMillis: Long) {
        if (current.coverage.lastMatchedDistance != null) {
            val broken = current.copy(coverage = current.coverage.withBrokenContinuity())
            activeRecord = broken
            persistIfDue(broken, nowEpochMillis)
        }
        publishLiveUpdate(nowEpochMillis)
    }

    suspend fun recordMatchedActiveFix(
        current: TrailWalkRecord,
        distanceAlongRoute: Double,
        follow: FollowStep,
        accuracyMeters: Double,
        matchedAt: Long,
        nowEpochMillis: Long
    ): Boolean {
        if (matchedAt < current.lastActivityAtEpochMillis) return false
        return if (current.phase == TrailWalkPhase.PAUSED) {
            val updated = current.copy(lastMatchedAtEpochMillis = matchedAt)
            activeRecord = updated
            hikeReminderController.walkObservedPausedProgress(
                distanceAlongRouteMeters = distanceAlongRoute,
                atEpochMillis = matchedAt
            )
            persistIfDue(updated, nowEpochMillis)
            false
        } else {
            val nextCoverage = current.coverage.withFollowed(follow, accuracyMeters)
            val updated = current.copy(
                coverage = nextCoverage,
                lastMatchedAtEpochMillis = matchedAt,
                lastFollowedDistanceMeters = distanceAlongRoute
            )
            activeRecord = updated
            val completed = updated.reachesEnd(distanceAlongRoute) &&
                finishWalk(TrailWalkEndReason.REACHED_END, nowEpochMillis) !is TrailWalkEnd.Refused
            if (!completed) {
                estimateFinishForDusk(updated, distanceAlongRoute, nowEpochMillis)
                publishLiveUpdate(nowEpochMillis)
                persistIfDue(updated, nowEpochMillis)
            }
            completed
        }
    }

    private fun estimateFinishForDusk(record: TrailWalkRecord, distanceAlongRoute: Double, nowEpochMillis: Long) {
        val profile = walkedProfile ?: return
        val secondsLeft = WalkTimeLeft.seconds(
            profile = profile,
            positionMeters = distanceAlongRoute,
            coverage = record.coverage,
            activeSeconds = record.activeSeconds(nowEpochMillis)
        ) ?: return
        // Dusk falls by the wall clock, and the reminder names times the hiker reads off it.
        val wallNow = clock.wallEpochMillis()
        val finishAt = wallNow + (secondsLeft * MILLIS_PER_SECOND).toLong()
        val hikeId = HikeId(record.hikeId)
        val coordinate = profile.coordinateAt(distanceAlongRoute)
        // Reads what is held and asks for nothing. Without a forecast, no time zone goes with the dusk
        // either: the reminder then keeps to the phone's own, the one of the clock it is read beside.
        val forecast = weatherRepository.daylightForWalk(hikeId, coordinate)
        hikeReminderController.walkFinishEstimated(
            finishAtEpochMillis = finishAt,
            civilDuskEpochMillis = WalkDusk.epochMillis(coordinate, forecast?.daylight?.civilDuskEpochMillis, wallNow),
            hikeId = hikeId,
            trailTitle = walkedTitle,
            atEpochMillis = wallNow,
            timeZoneId = forecast?.timeZoneId
        )
    }

    fun advancePendingAutoStart(
        hike: Hike,
        profile: RouteProfile,
        distanceMeters: Double,
        accuracyMeters: Double,
        matchedAt: Long,
        passedEnds: PassedEnds?
    ): TrailWalkRecord? {
        if (!canAutoStart(hike) || profile.totalDistanceMeters <= 0.0) {
            if (pendingStart?.hikeId == hike.id.value) pendingStart = null
            return null
        }
        val revision = foregroundRevision?.takeIf { hike === foregroundHike }
            ?: TrailWalkRecord.routeRevision(hike.route)
        val existing = pendingStart
        val canExtend = existing != null &&
            existing.hikeId == hike.id.value &&
            existing.record.routeRevision == revision
        val updated = if (canExtend) {
            existing.withRecordedMatch(distanceMeters, matchedAt, passedEnds)
        } else {
            PendingWalkStart.start(
                hikeId = hike.id.value,
                routeDistanceMeters = profile.totalDistanceMeters,
                endsApartMeters = PendingWalkStart.endsApartMeters(profile),
                routeRevision = revision,
                distanceMeters = distanceMeters,
                atEpochMillis = matchedAt
            )
        }
        return if (!updated.isConfirmed) {
            pendingStart = updated
            null
        } else {
            pendingStart = null
            updated.confirmedRecord.let { base ->
                base.copy(coverage = base.coverage.withRecordedMatch(distanceMeters, accuracyMeters))
            }
        }
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1000.0
        private const val PERCENT_SCALE = 100.0
        private const val MAX_PERCENT = 100
        private const val NO_JUNCTION_INDEX = -1

        fun metersLeftOf(record: TrailWalkRecord): Double {
            val position = record.lastFollowedDistanceMeters ?: return record.routeDistanceMeters
            return WalkTimeLeft.metersAhead(position, record.coverage, record.routeDistanceMeters)
        }
    }
}

/**
 * Ends [record] in the store, to its end though whoever asked is gone, as when the hike's sheet closes:
 * a walk ended on disk alone would go on being followed, and its next checkpoint would put it back there.
 */
private suspend fun HikeRepository.storeEnding(
    record: TrailWalkRecord,
    endedAtEpochMillis: Long,
    reason: TrailWalkEndReason,
    generation: Long?
): Result<HikeWalk?> = withContext(NonCancellable) { finishWalk(record, endedAtEpochMillis, reason, generation) }

/** A walk already over, with its last match and reason fixed until the store accepts it. */
private class OwedEnding(
    val record: TrailWalkRecord,
    val endedAtEpochMillis: Long,
    val reason: TrailWalkEndReason,
    val generation: Long?
)

/**
 * How an ending is felt: an End the hiker asked for (the sheet, the map controls, *Record
 * Instead*) by its outcome, and a walk that reached the end of its trail as kept, since nobody
 * tapped anything for it. A walk ended by a redrawn route or left abandoned says nothing.
 */
private fun endHaptic(reason: TrailWalkEndReason, end: TrailWalkEnd): ActivityHaptic? = when (reason) {
    TrailWalkEndReason.ENDED -> when (end) {
        is TrailWalkEnd.Kept -> ActivityHaptic.SAVED
        TrailWalkEnd.Discarded -> ActivityHaptic.DISCARDED
        TrailWalkEnd.Refused -> ActivityHaptic.FAILED
        TrailWalkEnd.Stale -> null
    }
    TrailWalkEndReason.REACHED_END -> if (end is TrailWalkEnd.Kept) ActivityHaptic.SAVED else null
    else -> null
}

/** The question whether the hiker left the trail [title] of this walk. */
internal fun TrailWalkRecord.offTrailQuestion(title: String): OffTrailQuestion = OffTrailQuestion(
    hikeId = HikeId(hikeId),
    trailTitle = title,
    walkStartedAtEpochMillis = startedAtEpochMillis
)
