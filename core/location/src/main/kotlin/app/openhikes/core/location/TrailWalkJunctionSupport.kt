package app.openhikes.core.location

import app.openhikes.core.model.JunctionAnnouncer
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.model.TrailWalkPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates junction reads and spoken engine lifecycle for [DefaultTrailWalkController].
 *
 * A walk's junctions are read once it is following with warnings on. A read on part of the graph
 * (an area not downloaded yet, a square out of signal) guides with what it found and is read again
 * when the downloaded areas change, and, if a square could not be fetched, when the app comes back
 * to the front. Each read replaces the junctions while keeping what has been said on the walk
 * ([JunctionAnnouncer.replacingJunctions]), so a late download never repeats a warning. A read
 * covering the whole line is not repeated. A walk an arrival started, or Android's restart of the
 * service brought back, while OpenHikes was closed ([TrailWalkRuntimeState.junctionsOnPhoneOnly])
 * reads only what the phone holds, with no network request, until the app comes to the front and
 * reads it in full. All state is guarded by [mutex].
 */
internal class TrailWalkJunctionSupport(
    private val runtime: TrailWalkRuntimeState,
    private val junctionProvider: TrailJunctionProvider,
    private val junctionVoice: JunctionVoice,
    private val applicationScope: CoroutineScope,
    private val mutex: Mutex,
    /** Publishes the controller's state under [mutex], after a read lands. */
    private val publishFlows: () -> Unit = {}
) {
    private var prepareJob: Job? = null

    /** The walk [prepareJob] reads for, so a read left over from an earlier walk never blocks this one's. */
    private var readWalk: Pair<String, String?>? = null
    private var isReadPartial: Boolean = false
    private var isReadOwed: Boolean = false

    /** Starts listening for coverage changes; call once from the owner's `init`. */
    fun observeCoverage() {
        applicationScope.launch {
            junctionProvider.coverageRevisions
                .distinctUntilChanged()
                .drop(1)
                .collect { mutex.withLock { onCoverageChangedLocked() } }
        }
    }

    fun syncLocked() {
        val record = runtime.activeRecord
        val profile = runtime.walkedProfile
        val canGuide = record != null && record.phase == TrailWalkPhase.FOLLOWING && profile != null
        if (!runtime.isJunctionWarningsEnabled || !canGuide) {
            cancelLocked(releaseVoice = record == null || !runtime.isJunctionWarningsEnabled)
            return
        }
        val readingThisWalk = prepareJob?.isActive == true && readWalk == (record.hikeId to record.walkId)
        if (runtime.junctionAnnouncer != null || readingThisWalk) return
        prepareJob?.cancel()
        runtime.callVoice { junctionVoice.prepare() }
        readLocked()
    }

    fun cancelLocked(releaseVoice: Boolean = true) {
        prepareJob?.cancel()
        prepareJob = null
        isReadPartial = false
        isReadOwed = false
        runtime.junctionAnnouncer = null
        runtime.junctionCoverage = TrailJunctionCoverage.UNKNOWN
        runtime.clearPendingJunctionCueTarget()
        runtime.callVoice {
            junctionVoice.stopSpeaking()
            if (releaseVoice) junctionVoice.release()
        }
    }

    fun onWarningsEnabledLocked() {
        runtime.callVoice {
            junctionVoice.resetRetryBudget()
            if (runtime.activeRecord?.phase == TrailWalkPhase.FOLLOWING) {
                junctionVoice.speak(JunctionSpeechPrompt.WarningsEnabled)
            }
        }
    }

    fun retrySpeechLocked(): Boolean {
        val active = runtime.activeRecord != null && runtime.isJunctionWarningsEnabled
        if (active) {
            runtime.callVoice { junctionVoice.retry() }
        }
        return active
    }

    fun onForegroundedLocked() {
        if (runtime.activeRecord != null && runtime.isJunctionWarningsEnabled) {
            runtime.callVoice { junctionVoice.onLocaleChanged() }
        }
        if (isReadOwed && prepareJob?.isActive != true && isGuidingLocked()) {
            readLocked()
        }
    }

    /**
     * The downloaded areas changed: a walk not read yet, or read on part of the graph, reads its
     * junctions again; one read on the whole line keeps them.
     */
    private fun onCoverageChangedLocked() {
        val needsRead = runtime.junctionAnnouncer == null || isReadPartial
        if (needsRead && isGuidingLocked()) {
            prepareJob?.cancel()
            readLocked()
        }
    }

    private fun readLocked() {
        val record = runtime.activeRecord ?: return
        val profile = runtime.walkedProfile ?: return
        val hikeId = record.hikeId
        val walkId = record.walkId
        val initialDirection = record.coverage.direction
        val earlier = runtime.junctionAnnouncer?.junctions.orEmpty()
        val onPhoneOnly = runtime.junctionsOnPhoneOnly
        isReadOwed = false
        readWalk = hikeId to walkId
        prepareJob = applicationScope.launch {
            val read = if (onPhoneOnly) {
                junctionProvider.junctionsOnPhone(profile, earlier)
            } else {
                junctionProvider.junctionsAlong(profile, earlier)
            }
            mutex.withLock {
                if (isReadyForJunctionsLocked(hikeId, walkId)) {
                    val announcer = runtime.junctionAnnouncer?.replacingJunctions(read.junctions)
                        ?: JunctionAnnouncer(read.junctions, initialDirection)
                    runtime.junctionAnnouncer = announcer
                    runtime.retargetPendingJunctionCue(announcer)
                    runtime.junctionCoverage = read.coverage
                    isReadPartial = read.isPartial
                    isReadOwed = read.awaitsNetwork
                    publishFlows()
                }
            }
        }
    }

    private fun isGuidingLocked(): Boolean {
        val record = runtime.activeRecord
        return record != null &&
            record.phase == TrailWalkPhase.FOLLOWING &&
            runtime.walkedProfile != null &&
            runtime.isJunctionWarningsEnabled
    }

    private fun isReadyForJunctionsLocked(hikeId: String, walkId: String?): Boolean {
        val active = runtime.activeRecord ?: return false
        val sameWalk = active.hikeId == hikeId && active.walkId == walkId
        return sameWalk && active.phase == TrailWalkPhase.FOLLOWING && runtime.isJunctionWarningsEnabled
    }
}
