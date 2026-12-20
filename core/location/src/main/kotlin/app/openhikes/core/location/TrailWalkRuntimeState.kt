package app.openhikes.core.location

import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.ArrivalConfirmation
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.JunctionAnnouncer
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.OffTrailPolicy
import app.openhikes.core.model.PendingWalkStart
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.WalkTimeLeft
import app.openhikes.core.model.WalkTimeLeftMark
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Internal mutable state and pure fix-processing support owned under [DefaultTrailWalkController]'s
 * mutex so each fix is evaluated sequentially without overlapping writes or races.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class TrailWalkRuntimeState(
    private val hikeRepository: HikeRepository,
    private val weatherRepository: WeatherRepository,
    private val locationFeed: LocationFeed,
    private val notificationController: LiveUpdateNotificationController,
    private val serviceBridge: RecordingServiceBridge,
    private val hikeReminderController: HikeReminderController,
    private val junctionVoice: JunctionVoice,
    private val isRecordingActive: () -> Boolean,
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

    var activeRecord: TrailWalkRecord? = null
    var walkedHike: Hike? = null
    var walkedProfile: RouteProfile? = null
    var foregroundHike: Hike? = null
    var foregroundProfile: RouteProfile? = null
    var pendingStart: PendingWalkStart? = null

    /** The armed trail an arrival noticed with OpenHikes closed waits at; see [ArrivalConfirmation]. */
    var arrivingHike: Hike? = null
    var arrivalId: String? = null
    var arrivalProfile: RouteProfile? = null
    var arrivalConfirmation: ArrivalConfirmation? = null

    /**
     * The walk was started by an arrival with OpenHikes closed: its junctions are read only from
     * what the phone holds until the app next comes to the front, so no request leaves the phone
     * the hiker did not open the app for.
     */
    var junctionsOnPhoneOnly: Boolean = false

    /**
     * Whether OpenHikes is on screen. An open trail screen watches GPS for its walk to start only
     * then: with *Allow all the time* granted for Background Trail Tracking, a screen left open
     * behind Home would otherwise keep GPS on for as long as the process lives.
     */
    var isAppInForeground: Boolean = true
    val endedHikeIds: MutableSet<HikeId> = HashSet()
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
    var ownsLocationUpdates: Boolean = false
    var startNotice: TrailWalkStartNotice? = null
    var offTrailQuestion: OffTrailQuestion? = null
    var lastEndedWalk: HikeWalk? = null
    var lastJunctionCue: app.openhikes.core.model.JunctionCue? = null
    private var activeCueTarget: PendingJunctionCueTarget? = null
    var permissionIssue: TrailWalkPermissionIssue? = null
    var followMarkerHikeId: HikeId? = null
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
        !isRecordingActive() &&
        !hike.isRecording &&
        hike.autoFollowEnabled &&
        hike.id !in endedHikeIds

    fun canStartByHand(hike: Hike): Boolean = activeRecord == null &&
        !isRecordingActive() &&
        !hike.isRecording

    fun currentSessionState(): TrailWalkSessionState {
        val record = activeRecord
        return TrailWalkSessionState(
            walkedHikeId = record?.let { HikeId(it.hikeId) },
            walkedHikeTitle = walkedHike?.displayTitle.orEmpty(),
            phase = record?.phase,
            walkStartedAtEpochMillis = record?.startedAtEpochMillis,
            walkId = record?.durableWalkId,
            startNotice = startNotice,
            offTrailQuestion = offTrailQuestion,
            lastEndedWalk = lastEndedWalk,
            isJunctionWarningsEnabled = isJunctionWarningsEnabled,
            isJunctionWarningsOffered = record != null,
            lastJunctionCue = lastJunctionCue,
            permissionIssue = permissionIssue,
            junctionSpeechStatus = junctionVoice.speechStatus.value,
            junctionCoverage = junctionCoverage,
            hapticCue = hapticCue,
            arrivingTrail = arrivingHike?.let {
                ArrivingTrail(hikeId = it.id, title = it.displayTitle, arrivalId = arrivalId.orEmpty())
            }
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
            followMarkerHikeId = followMarkerHikeId,
            followMarkerDistanceMeters = followMarkerDistanceMeters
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

    fun syncLocationFeed(): LocationRegistrationResult? {
        val desiredProfile = if (isRecordingActive()) null else desiredLocationProfile()
        return when {
            isRecordingActive() -> {
                ownsLocationUpdates = false
                null
            }
            desiredProfile != null -> {
                val currentProfile = locationFeed.activeProfile.value
                val result = if (!ownsLocationUpdates || currentProfile == null) {
                    locationFeed.startUpdates(desiredProfile)
                } else if (currentProfile != desiredProfile) {
                    locationFeed.updateProfile(desiredProfile)
                } else {
                    LocationRegistrationResult.Registered
                }
                ownsLocationUpdates = result is LocationRegistrationResult.Registered
                result
            }
            else -> {
                if (ownsLocationUpdates) {
                    locationFeed.stopUpdates()
                    ownsLocationUpdates = false
                }
                null
            }
        }
    }

    fun recordPermissionIssueFrom(result: LocationRegistrationResult?) {
        result?.trailWalkIssue()?.let { permissionIssue = it }
    }

    fun stopServiceIfUnused() {
        if (!isRecordingActive()) {
            serviceBridge.stopService()
        }
    }

    fun refreshLocationPermission() {
        locationFeed.refreshPermissionStatus()
    }

    fun needsPausedWatchLocation(): Boolean = !isRecordingActive() &&
        locationFeed.permissionStatus.value == LocationPermissionStatus.GRANTED_FINE &&
        activeRecord?.phase == TrailWalkPhase.PAUSED &&
        hikeReminderController.isWatchingPausedWalk

    fun disarmPausedWalkWatch() {
        hikeReminderController.walkDidResumeOrEnd()
    }

    private fun desiredLocationProfile(): RecordingEnergyProfile? {
        if (locationFeed.permissionStatus.value != LocationPermissionStatus.GRANTED_FINE) return null
        val wantsPrecise = activeRecord?.phase == TrailWalkPhase.FOLLOWING ||
            arrivalConfirmation != null ||
            (isAppInForeground && foregroundHike?.let { !it.isRecording && it.autoFollowEnabled } == true)
        val wantsPausedWatch = activeRecord?.phase == TrailWalkPhase.PAUSED &&
            hikeReminderController.isWatchingPausedWalk
        return when {
            wantsPrecise -> RecordingEnergyProfile.Precise
            wantsPausedWatch -> RecordingEnergyProfile.PausedWatch
            else -> null
        }
    }

    fun publishLiveUpdate(nowEpochMillis: Long) {
        val record = activeRecord ?: return
        val progress = currentProgressState(nowEpochMillis)
        val runState = if (record.phase == TrailWalkPhase.PAUSED) {
            LiveUpdateRunState.PAUSED
        } else {
            LiveUpdateRunState.FOLLOWING
        }
        val payload = LiveUpdatePayload(
            kind = LiveUpdateKind.FOLLOWING,
            sessionId = record.durableWalkId,
            title = walkedHike?.displayTitle.orEmpty(),
            runState = runState,
            distanceMeters = progress.metersLeft,
            timerStartEpochMillis = if (record.phase == TrailWalkPhase.FOLLOWING) {
                nowEpochMillis - (record.activeSeconds(nowEpochMillis) * MILLIS_PER_SECOND).toLong()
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
        activeRecord = if (record.routeRevision == null && hike.route.isNotEmpty()) {
            record.stampedAlong(hike.route)
        } else {
            record
        }
        walkedHike = hike
        walkedProfile = profile ?: RouteProfile.from(hike.route)
        endedHikeIds.remove(hike.id)
        pendingStart = null
        lastEndedWalk = null
        offTrailQuestion = null
        lastJunctionCue = null
        activeCueTarget = null
        isJunctionFeedParked = false
        lastIsOnRoute = true
        callVoice { junctionVoice.stopSpeaking() }
    }

    fun syncWalkPauseReminder(record: TrailWalkRecord, hike: Hike?) {
        if (record.phase == TrailWalkPhase.PAUSED) {
            offTrailQuestion = null
            hikeReminderController.walkDidPause(
                hikeId = HikeId(record.hikeId),
                trailTitle = hike?.displayTitle.orEmpty(),
                anchorDistanceMeters = record.lastFollowedDistanceMeters ?: record.coverage.furthestDistanceMeters,
                pausedAtEpochMillis = record.phaseChangedAtEpochMillis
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
        val closing = activeRecord ?: return TrailWalkEnd.Discarded
        val endedAt = if (endsAtLastActivity) {
            min(closing.lastActivityAtEpochMillis, nowEpochMillis)
        } else {
            nowEpochMillis
        }
        val result = hikeRepository.finishWalk(closing, endedAt, reason)
        val end = if (result.isFailure) {
            lastPersistedAtMillis = null
            TrailWalkEnd.Refused
        } else {
            val saved = result.getOrNull()
            val endedId = HikeId(closing.hikeId)
            clearActiveWalkState()
            hikeReminderController.walkDidResumeOrEnd()
            hikeReminderController.walkDidStopFollowing()
            if (reason != TrailWalkEndReason.ABANDONED) {
                endedHikeIds.add(endedId)
            }
            if (saved != null && reason != TrailWalkEndReason.ABANDONED) {
                lastEndedWalk = saved
            }
            notificationController.endFollowing()
            if (!isRecordingActive()) {
                serviceBridge.stopService()
            }
            syncLocationFeed()
            if (saved != null) TrailWalkEnd.Kept(saved) else TrailWalkEnd.Discarded
        }
        endHaptic(reason, end)?.let(::signal)
        if (end is TrailWalkEnd.Kept) walkWasKept(end.walk)
        return end
    }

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
        } else {
            null
        }
        val end = finishWalk(TrailWalkEndReason.ENDED, nowEpochMillis, endsAtLastActivity = true)
        return TrailWalkHandOff(end = end, seed = seed.takeIf { end !is TrailWalkEnd.Refused })
    }

    fun clearActiveWalkState() {
        activeRecord = null
        walkedHike = null
        walkedProfile = null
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

    suspend fun persistMilestone(record: TrailWalkRecord, nowEpochMillis: Long): Boolean {
        val result = hikeRepository.saveWalkInProgress(HikeId(record.hikeId), record)
        return if (result.isSuccess) {
            lastPersistedAtMillis = nowEpochMillis
            lastPersistedRecord = record
            true
        } else {
            false
        }
    }

    suspend fun persistIfDue(record: TrailWalkRecord, nowEpochMillis: Long) {
        if (lastPersistedRecord == record) return
        val last = lastPersistedAtMillis
        val due = last == null || (nowEpochMillis - last) >= TrailWalkPolicy.PERSIST_INTERVAL_MILLIS
        if (due) {
            persistMilestone(record, nowEpochMillis)
        }
    }

    fun evaluateOffTrailAndJunctions(
        fix: LocationFix,
        distanceAlongRoute: Double,
        offRouteMeters: Double,
        nowEpochMillis: Long
    ) {
        val record = activeRecord ?: return
        if (record.phase != TrailWalkPhase.FOLLOWING) return
        val onTrail = offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        lastIsOnRoute = onTrail
        val questionUpdate = try {
            suppressAsyncOffTrailCallback = true
            hikeReminderController.walkObservedOffTrail(
                offRouteMeters = offRouteMeters,
                hikeId = HikeId(record.hikeId),
                trailTitle = walkedHike?.displayTitle.orEmpty(),
                atEpochMillis = nowEpochMillis
            )
        } finally {
            suppressAsyncOffTrailCallback = false
        }
        when (questionUpdate) {
            true -> offTrailQuestion = OffTrailQuestion(
                hikeId = HikeId(record.hikeId),
                trailTitle = walkedHike?.displayTitle.orEmpty(),
                walkStartedAtEpochMillis = record.startedAtEpochMillis
            )
            false -> offTrailQuestion = null
            null -> Unit
        }
        evaluateJunctionCue(distanceAlongRoute, offRouteMeters, onTrail, fix)
    }

    private fun evaluateJunctionCue(
        distanceAlongRoute: Double,
        offRouteMeters: Double,
        onTrail: Boolean,
        @Suppress("UNUSED_PARAMETER") fix: LocationFix
    ) {
        if (!isJunctionWarningsEnabled || isJunctionFeedParked) return
        if (offRouteMeters > OffTrailPolicy.PARK_JUNCTION_FEED_METERS) {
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

    fun verifyFineLocationPermission(): Boolean {
        locationFeed.refreshPermissionStatus()
        return when (locationFeed.permissionStatus.value) {
            LocationPermissionStatus.GRANTED_FINE -> {
                permissionIssue = null
                true
            }
            LocationPermissionStatus.GRANTED_COARSE -> {
                permissionIssue = TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED
                false
            }
            LocationPermissionStatus.DENIED -> {
                permissionIssue = TrailWalkPermissionIssue.LOCATION_DENIED
                false
            }
        }
    }

    fun recordLocationPermissionDenied(hasCoarse: Boolean) {
        locationFeed.refreshPermissionStatus()
        val status = locationFeed.permissionStatus.value
        permissionIssue = if (hasCoarse || status == LocationPermissionStatus.GRANTED_COARSE) {
            TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED
        } else {
            TrailWalkPermissionIssue.LOCATION_DENIED
        }
    }

    fun tryEnsureServiceStarted(): Boolean = try {
        serviceBridge.ensureStarted()
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        false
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
            val nextCoverage = current.coverage.withRecordedMatch(distanceAlongRoute, accuracyMeters)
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
        val finishAt = nowEpochMillis + (secondsLeft * MILLIS_PER_SECOND).toLong()
        val hikeId = HikeId(record.hikeId)
        val coordinate = profile.coordinateAt(distanceAlongRoute)
        val walkDaylight = weatherRepository.daylightForWalk(hikeId, coordinate)
        hikeReminderController.walkFinishEstimated(
            finishAtEpochMillis = finishAt,
            civilDuskEpochMillis = walkDaylight?.daylight?.civilDuskEpochMillis,
            hikeId = hikeId,
            trailTitle = walkedHike?.displayTitle.orEmpty(),
            atEpochMillis = nowEpochMillis,
            timeZoneId = walkDaylight?.timeZoneId
        )
    }

    fun advancePendingAutoStart(
        hike: Hike,
        profile: RouteProfile,
        distanceMeters: Double,
        accuracyMeters: Double,
        matchedAt: Long,
        nowEpochMillis: Long
    ): TrailWalkRecord? {
        if (!canAutoStart(hike) || profile.totalDistanceMeters <= 0.0) {
            if (pendingStart?.hikeId == hike.id.value) pendingStart = null
            return null
        }
        val revision = TrailWalkRecord.routeRevision(hike.route)
        val existing = pendingStart
        val canExtend = existing != null &&
            existing.hikeId == hike.id.value &&
            existing.record.routeRevision == revision &&
            !existing.isExpired(nowEpochMillis)
        val updated = if (canExtend) {
            existing.withRecordedMatch(distanceMeters, matchedAt)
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
