package app.openhikes.core.testing.android

import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.OffTrailQuestion
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.location.TrailWalkHandOff
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.location.TrailWalkPhaseChange
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.location.TrailWalkStartNotice
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Controllable in-memory [TrailWalkController] fake for ViewModel and Compose screen tests.
 *
 * [setAutoFollowEnabled] stores Follow This Trail in [autoFollowStore] and records the change only
 * once it is stored, as the real walk does; with no store, every change counts as stored.
 *
 * A walk has the id the app stores it under from its start to its end, and what was shown of the
 * last one goes when the next begins. The fake follows nothing: every walk it ends was long enough
 * to keep, and every new route is one the walk was not measured on.
 */
@Suppress("TooManyFunctions")
class FakeTrailWalkController(
    initialSession: TrailWalkSessionState = TrailWalkSessionState(),
    initialProgress: TrailWalkProgressState = TrailWalkProgressState(),
    private val autoFollowStore: HikeRepository? = null
) : TrailWalkController {
    private val sessionFlow = MutableStateFlow(initialSession)
    private val progressFlow = MutableStateFlow(initialProgress)

    override val sessionState: StateFlow<TrailWalkSessionState> = sessionFlow.asStateFlow()
    override val progressState: StateFlow<TrailWalkProgressState> = progressFlow.asStateFlow()

    var activeSecondsValue: Double = 0.0
    var nextEndResult: TrailWalkEnd? = null
    var nextStartByHandResult: Boolean? = null
    var nextPauseResult: Boolean? = null
    var nextResumeResult: Boolean? = null
    var endWalkGate: CompletableDeferred<Unit>? = null
    var phaseGate: CompletableDeferred<Unit>? = null
    private var nextFakeStartEpochMillis: Long = DEFAULT_FAKE_START_EPOCH_MILLIS
    var startByHandCalls: Int = 0
        private set
    var pauseCalls: Int = 0
        private set
    var resumeCalls: Int = 0
        private set
    var endCalls: Int = 0
        private set

    /** What [handOffToRecording] hands over with a walk it ends. */
    var nextHandOffSeed: RecordingSeed? = null
    var handOffCalls: Int = 0
        private set

    /** The walk saved before the process ended, which [restoreAtLaunch] brings back. */
    var sessionRestoredAtLaunch: TrailWalkSessionState? = null

    /** Holds [restoreAtLaunch] before the walk is back. */
    var restoreGate: CompletableDeferred<Unit>? = null
    var restoreCalls: Int = 0
        private set
    var retryJunctionSpeechCalls: Int = 0
        private set
    var nextRetryJunctionSpeechStatus: JunctionSpeechStatus = JunctionSpeechStatus.READY
    var lastAutoFollowChange: Pair<HikeId, Boolean>? = null
        private set

    /** Every Follow change stored through the engine, in order. */
    val autoFollowChanges: MutableList<Pair<HikeId, Boolean>> = mutableListOf()

    /** When set, the next junction warnings change fails to save and leaves the session as it was. */
    var nextJunctionWarningsSaveFails: Boolean = false

    /** When set, junction warnings saves wait here, as a slow write would. */
    var junctionWarningsGate: CompletableDeferred<Unit>? = null

    /** Every junction warnings value the fake stored, in order. */
    val junctionWarningsSaves: MutableList<Boolean> = mutableListOf()
    val routeChangedHikeIds: MutableList<HikeId> = mutableListOf()

    fun setSession(state: TrailWalkSessionState) {
        sessionFlow.value = state
    }

    fun setProgress(state: TrailWalkProgressState) {
        progressFlow.value = state
    }

    fun emitStartNotice(hikeId: HikeId, title: String) = beginWalk(hikeId, title, TrailWalkStartNotice(hikeId, title))

    private fun beginWalk(hikeId: HikeId, title: String, startNotice: TrailWalkStartNotice?) {
        val startedAt = nextFakeStartEpochMillis
        nextFakeStartEpochMillis += FAKE_START_STEP_MILLIS
        sessionFlow.update {
            it.copy(
                walkedHikeId = hikeId,
                walkedHikeTitle = title,
                phase = TrailWalkPhase.FOLLOWING,
                walkStartedAtEpochMillis = startedAt,
                walkId = storedWalkId(hikeId, startedAt),
                startNotice = startNotice,
                offTrailQuestion = null,
                lastEndedWalk = null,
                isJunctionWarningsOffered = true,
                lastJunctionCue = null,
                isLocationConfirmed = true,
                isLocationOff = false
            )
        }
    }

    private fun storedWalkId(hikeId: HikeId, startedAtEpochMillis: Long): String = TrailWalkRecord(
        hikeId = hikeId.value,
        startedAtEpochMillis = startedAtEpochMillis,
        routeDistanceMeters = FAKE_ROUTE_METERS
    ).durableWalkId

    fun emitOffTrailQuestion(
        hikeId: HikeId,
        title: String,
        walkStartedAtEpochMillis: Long? = null,
        handOffFailed: Boolean = false
    ) {
        sessionFlow.update { current ->
            val startedAt = walkStartedAtEpochMillis
                ?: current.walkStartedAtEpochMillis?.takeIf { current.walkedHikeId == hikeId }
                ?: 0L
            current.copy(
                offTrailQuestion = OffTrailQuestion(
                    hikeId = hikeId,
                    trailTitle = title,
                    walkStartedAtEpochMillis = startedAt,
                    handOffFailed = handOffFailed
                )
            )
        }
    }

    override fun activeSeconds(): Double = activeSecondsValue

    override suspend fun restoreAtLaunch() {
        restoreCalls += 1
        restoreGate?.await()
        sessionRestoredAtLaunch?.let { sessionFlow.value = it }
        sessionRestoredAtLaunch = null
    }

    override fun selectForegroundHike(hikeId: HikeId) = Unit
    override fun attachForegroundHike(hike: Hike, profile: RouteProfile, generation: Long?) = Unit

    override fun detachForegroundHike(hikeId: HikeId) = Unit

    override suspend fun startByHand(hikeId: HikeId, expectedGeneration: Long?): Boolean {
        startByHandCalls += 1
        val refusedByTest = nextStartByHandResult?.also { nextStartByHandResult = null } == false
        // Like the real controller, a walk already under way refuses another start.
        if (refusedByTest || sessionFlow.value.walkedHikeId != null) return false
        val title = autoFollowStore?.observeHike(hikeId)?.first()?.displayTitle.orEmpty()
        beginWalk(hikeId, title, startNotice = null)
        progressFlow.update { it.copy(hikeId = hikeId) }
        return true
    }

    override suspend fun pause(): Boolean {
        pauseCalls += 1
        val override = nextPauseResult?.also { nextPauseResult = null }
        // One that waits for Location is paused by the app, and becomes the hiker's own pause.
        val canPause = override != false && sessionFlow.value.controlPhase == TrailWalkPhase.FOLLOWING
        if (canPause) {
            sessionFlow.update {
                it.copy(phase = TrailWalkPhase.PAUSED, offTrailQuestion = null, isLocationOff = false)
            }
        }
        return canPause
    }

    override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange {
        phaseGate?.await()
        return when {
            sessionFlow.value.activeWalkKey != expectedWalk || sessionFlow.value.phase != TrailWalkPhase.FOLLOWING ->
                TrailWalkPhaseChange.STALE
            pause() -> TrailWalkPhaseChange.CHANGED
            else -> TrailWalkPhaseChange.REFUSED
        }
    }

    override suspend fun resume(): Boolean {
        resumeCalls += 1
        val override = nextResumeResult?.also { nextResumeResult = null }
        val canResume = override != false && sessionFlow.value.phase == TrailWalkPhase.PAUSED
        if (canResume) {
            sessionFlow.update { it.copy(phase = TrailWalkPhase.FOLLOWING, isLocationConfirmed = true) }
        }
        return canResume
    }

    override suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange {
        phaseGate?.await()
        return when {
            sessionFlow.value.activeWalkKey != expectedWalk || sessionFlow.value.phase != TrailWalkPhase.PAUSED ->
                TrailWalkPhaseChange.STALE
            resume() -> TrailWalkPhaseChange.CHANGED
            sessionFlow.value.permissionIssue != null -> TrailWalkPhaseChange.PERMISSION_DENIED
            else -> TrailWalkPhaseChange.REFUSED
        }
    }

    override suspend fun pause(expectedWalk: AskedWalkKey, expectedWalkId: String): TrailWalkPhaseChange =
        if (sessionFlow.value.walkId != expectedWalkId) TrailWalkPhaseChange.STALE else pause(expectedWalk)

    override suspend fun resume(expectedWalk: AskedWalkKey, expectedWalkId: String): TrailWalkPhaseChange =
        if (sessionFlow.value.walkId != expectedWalkId) TrailWalkPhaseChange.STALE else resume(expectedWalk)

    override suspend fun endWalk(expectedWalk: AskedWalkKey?): TrailWalkEnd {
        endWalkGate?.await()
        if (expectedWalk != null && sessionFlow.value.activeWalkKey != expectedWalk) {
            return TrailWalkEnd.Stale
        }
        endCalls += 1
        val override = nextEndResult?.also { nextEndResult = null }
        val hikeId = sessionFlow.value.walkedHikeId
        return when {
            override != null -> {
                if (override !is TrailWalkEnd.Refused && override !is TrailWalkEnd.Stale) {
                    clearSession((override as? TrailWalkEnd.Kept)?.walk)
                }
                override
            }
            hikeId == null -> TrailWalkEnd.Discarded
            else -> TrailWalkEnd.Kept(keepWalk(hikeId, TrailWalkEndReason.ENDED))
        }
    }

    /** Ends the walk under way as one kept: under the id and start it had. */
    private fun keepWalk(hikeId: HikeId, reason: TrailWalkEndReason): HikeWalk {
        val startedAt = sessionFlow.value.walkStartedAtEpochMillis ?: 0L
        val saved = HikeWalk(
            id = sessionFlow.value.walkId ?: storedWalkId(hikeId, startedAt),
            hikeId = hikeId,
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = startedAt + FAKE_WALK_MILLIS,
            distanceMeters = FAKE_WALKED_METERS,
            durationSeconds = FAKE_WALK_MILLIS / MILLIS_PER_SECOND,
            coveredIntervals = listOf(0.0, FAKE_WALKED_METERS),
            furthestDistanceMeters = FAKE_WALKED_METERS,
            routeDistanceMeters = FAKE_ROUTE_METERS,
            endReason = reason
        )
        clearSession(saved)
        return saved
    }

    override suspend fun handOffToRecording(expectedWalk: AskedWalkKey): TrailWalkHandOff {
        handOffCalls += 1
        val end = endWalk(expectedWalk)
        val ended = end is TrailWalkEnd.Kept || end == TrailWalkEnd.Discarded
        return TrailWalkHandOff(end = end, seed = nextHandOffSeed.takeIf { ended })
    }

    override suspend fun commitSyncedFollow(hikeId: HikeId, enabled: Boolean, commit: suspend () -> Boolean): Boolean {
        if (!commit()) return false
        lastAutoFollowChange = hikeId to enabled
        autoFollowChanges += hikeId to enabled
        return true
    }

    override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean, expectedGeneration: Long?): Boolean {
        val stored = try {
            autoFollowStore?.setAutoFollowEnabled(hikeId, enabled, expectedGeneration)?.isSuccess ?: true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (stored) {
            lastAutoFollowChange = hikeId to enabled
            autoFollowChanges += hikeId to enabled
        }
        return stored
    }

    override fun onHikeDeleted(hikeId: HikeId) {
        if (sessionFlow.value.walkedHikeId == hikeId) {
            clearSession(null)
        }
    }

    override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) {
        routeChangedHikeIds.add(hikeId)
        if (sessionFlow.value.walkedHikeId == hikeId) {
            keepWalk(hikeId, TrailWalkEndReason.ROUTE_CHANGED)
        }
    }

    override fun dismissStartNotice() {
        sessionFlow.update { it.copy(startNotice = null) }
    }

    override fun keepFollowingAfterOffTrail(expectedWalk: AskedWalkKey?) {
        sessionFlow.update { current ->
            if (expectedWalk == null || current.offTrailQuestion?.walkKey == expectedWalk) {
                current.copy(offTrailQuestion = null)
            } else {
                current
            }
        }
    }

    override fun consumeLastEndedWalk() {
        sessionFlow.update { it.copy(lastEndedWalk = null) }
    }

    override fun consumeLastEndedWalk(walkId: String) {
        sessionFlow.update { current ->
            if (current.lastEndedWalk?.id == walkId) current.copy(lastEndedWalk = null) else current
        }
    }

    override fun onLocationPermissionDenied(hasCoarse: Boolean) {
        sessionFlow.update {
            it.copy(
                permissionIssue = if (hasCoarse) {
                    TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED
                } else {
                    TrailWalkPermissionIssue.LOCATION_DENIED
                }
            )
        }
    }

    override fun dismissPermissionIssue() {
        sessionFlow.update { it.copy(permissionIssue = null) }
    }

    override suspend fun setJunctionWarningsEnabled(enabled: Boolean): Boolean {
        junctionWarningsGate?.await()
        if (nextJunctionWarningsSaveFails) {
            nextJunctionWarningsSaveFails = false
            return false
        }
        junctionWarningsSaves += enabled
        sessionFlow.update { it.copy(isJunctionWarningsEnabled = enabled) }
        return true
    }

    override fun retryJunctionSpeech() {
        retryJunctionSpeechCalls += 1
        sessionFlow.update { it.copy(junctionSpeechStatus = nextRetryJunctionSpeechStatus) }
    }

    override fun onAppForegrounded() = Unit

    /** Lets go of the walk; one that was not kept leaves the last one kept shown as it was. */
    private fun clearSession(kept: HikeWalk?) {
        sessionFlow.update {
            it.copy(
                walkedHikeId = null,
                walkedHikeTitle = "",
                phase = null,
                walkStartedAtEpochMillis = null,
                walkId = null,
                startNotice = null,
                offTrailQuestion = null,
                lastEndedWalk = kept ?: it.lastEndedWalk,
                isJunctionWarningsOffered = false,
                lastJunctionCue = null,
                junctionSpeechStatus = JunctionSpeechStatus.IDLE,
                isLocationConfirmed = false,
                isLocationOff = false
            )
        }
        progressFlow.value = TrailWalkProgressState()
    }

    private companion object {
        const val DEFAULT_FAKE_START_EPOCH_MILLIS = 1_781_510_400_000L
        const val FAKE_START_STEP_MILLIS = 60_000L
        const val FAKE_WALK_MILLIS = 60_000L
        const val MILLIS_PER_SECOND = 1_000.0
        const val FAKE_WALKED_METERS = 500.0
        const val FAKE_ROUTE_METERS = 1_000.0
    }
}
