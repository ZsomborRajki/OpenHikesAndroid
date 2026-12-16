package app.openhikes.core.location

import app.openhikes.core.model.JunctionAnnouncer
import app.openhikes.core.model.TrailWalkPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates junction detection jobs and spoken engine lifecycle for [DefaultTrailWalkController].
 */
internal class TrailWalkJunctionSupport(
    private val runtime: TrailWalkRuntimeState,
    private val junctionProvider: TrailJunctionProvider,
    private val junctionVoice: JunctionVoice,
    private val applicationScope: CoroutineScope,
    private val mutex: Mutex
) {
    private var prepareJob: Job? = null

    fun syncLocked() {
        val record = runtime.activeRecord
        val profile = runtime.walkedProfile
        val canGuide = record != null && record.phase == TrailWalkPhase.FOLLOWING && profile != null
        if (!runtime.isJunctionWarningsEnabled || !canGuide) {
            cancelLocked(releaseVoice = record == null || !runtime.isJunctionWarningsEnabled)
            return
        }
        if (runtime.junctionAnnouncer != null || prepareJob?.isActive == true) return
        runtime.callVoice { junctionVoice.prepare() }
        val hikeId = record.hikeId
        val walkId = record.walkId
        val initialDirection = record.coverage.direction
        prepareJob = applicationScope.launch {
            val junctions = junctionProvider.junctionsAlong(profile)
            mutex.withLock {
                if (isReadyForJunctionsLocked(hikeId, walkId)) {
                    runtime.junctionAnnouncer = JunctionAnnouncer(junctions, initialDirection)
                }
            }
        }
    }

    fun cancelLocked(releaseVoice: Boolean = true) {
        prepareJob?.cancel()
        prepareJob = null
        runtime.junctionAnnouncer = null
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
    }

    private fun isReadyForJunctionsLocked(hikeId: String, walkId: String?): Boolean {
        val active = runtime.activeRecord ?: return false
        val sameWalk = active.hikeId == hikeId && active.walkId == walkId
        return sameWalk && active.phase == TrailWalkPhase.FOLLOWING && runtime.isJunctionWarningsEnabled
    }
}
