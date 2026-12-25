package app.openhikes.wear.complication

import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchGlance
import app.openhikes.core.model.WatchGlanceOrder
import app.openhikes.core.model.WatchGlancePhase
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.tile.PhoneRecordingTileContent.Companion.needsHiker
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The [WatchGlance] of what goes on right now, read from the same three states the watch's app
 * draws, in the unit it draws them in: the watch's own recording, the phone's, and the trail followed
 * on the watch, which the tile leaves out.
 */
class WatchGlances(
    private val repository: PhoneRecordingRepository,
    private val watchRecording: StateFlow<WatchRecordingState>,
    private val following: StateFlow<TrailFollowState?>,
    private val units: WatchDistanceUnitSource,
    private val clock: HikeClock
) {
    @Inject
    constructor(
        repository: PhoneRecordingRepository,
        recorder: WatchRecorder,
        follow: TrailFollowController,
        units: WatchDistanceUnitSource,
        clock: HikeClock
    ) : this(repository, recorder.state, follow.state, units, clock)

    /** Something [current] is made of changed, or might have. */
    val changes: Flow<Unit> = combine(repository.state, watchRecording, following, units.unit) { _, _, _, _ -> }

    /** `null` until this process has read the journal, which a hike may be in, and the unit it kept. */
    fun current(): WatchGlance? {
        val watch = watchRecording.value
        val unit = units.unit.value
        if (watch == WatchRecordingState.Loading || unit == null) return null
        return WatchGlanceOrder.first(
            watchRecording = (watch as? WatchRecordingState.Active)?.let { glance(it, unit) },
            phoneRecording = phoneGlance(unit),
            // The end of the trail ends the follow, though its screen stays until the hiker closes it.
            watchFollow = following.value?.takeUnless { it.reading.hasReachedEnd }?.let { glance(it, unit) },
            waitingHike = watch.takeIf { it.needsHiker }?.let { waitingGlance(it, unit) }
        ) ?: WatchGlance.Idle
    }

    /**
     * [current], for a process that may have started just now to answer. The journal is read first,
     * and a phone not heard from yet in this process is asked and waited for a moment, so the face
     * goes neither to a way into the app and back while the phone records, nor on showing a hike
     * that ended while the app was gone. The watch's own recording waits for no phone.
     *
     * Always answers within [ANSWER_MILLIS]. A disk slower than that gets a way into the app, since a
     * face must not go on showing what may have ended, and [WatchComplicationSync] asks for the hike
     * as soon as the journal is read.
     */
    suspend fun settled(): WatchGlance {
        withTimeoutOrNull(ANSWER_MILLIS) {
            units.settled()
            val watch = watchRecording.first { it != WatchRecordingState.Loading }
            val isPhoneUnknown = repository.state.value.display == WatchPhoneRecordingDisplay.Checking
            if (isPhoneUnknown && watch !is WatchRecordingState.Active) {
                repository.requestReadingIfQuiet()
                withTimeoutOrNull(PHONE_WAIT_MILLIS) {
                    repository.state.first { it.display != WatchPhoneRecordingDisplay.Checking }
                }
            }
        }
        return current() ?: WatchGlance.Idle
    }

    private fun glance(active: WatchRecordingState.Active, unit: DistanceUnit): WatchGlance {
        val phase = when {
            active.isAutoPaused -> WatchGlancePhase.AUTO_PAUSED
            active.isPaused -> WatchGlancePhase.PAUSED
            else -> WatchGlancePhase.RECORDING
        }
        return WatchGlance.Recording(
            isOnPhone = false,
            phase = phase,
            elapsedMillis = active.clock.activeMillisAt(clock.nowEpochMillis()),
            distanceMeters = active.distanceMeters,
            distanceUnit = unit,
            validForMillis = WatchGlance.ownValidForMillis(phase)
        )
    }

    /** The phone's hike, for as long as its last reading is believed. Paused is paused, as on the tile. */
    private fun phoneGlance(unit: DistanceUnit): WatchGlance? {
        val now = clock.monotonicMillis()
        val phone = repository.state.value.expiredAt(now).display as? WatchPhoneRecordingDisplay.Active ?: return null
        return WatchGlance.Recording(
            isOnPhone = true,
            phase = if (phone.isPaused) WatchGlancePhase.PAUSED else WatchGlancePhase.RECORDING,
            elapsedMillis = (phone.held.elapsedSecondsAt(now) * MILLIS_PER_SECOND).toLong(),
            distanceMeters = phone.recording.distanceMeters,
            distanceUnit = unit,
            validForMillis = phone.held.millisUntilExpiryAt(now)
        )
    }

    private fun glance(follow: TrailFollowState, unit: DistanceUnit): WatchGlance = WatchGlance.Following(
        hikeId = follow.hikeId,
        metersLeft = follow.reading.metersLeft,
        coveredFraction = follow.reading.coveredFraction,
        distanceUnit = unit
    )

    private fun waitingGlance(watch: WatchRecordingState, unit: DistanceUnit): WatchGlance = when (watch) {
        is WatchRecordingState.Interrupted -> WatchGlance.Waiting(isUnsaved = false, watch.distanceMeters, unit)
        is WatchRecordingState.Unsaved -> WatchGlance.Waiting(isUnsaved = true, watch.distanceMeters, unit)
        else -> WatchGlance.Waiting(isUnsaved = false)
    }

    private companion object {
        /** Well inside the 20 seconds or so the system waits, the start of the process included. */
        const val ANSWER_MILLIS = 10_000L

        /** Longer than a phone in reach is given to answer. */
        const val PHONE_WAIT_MILLIS = PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 2_000L
        const val MILLIS_PER_SECOND = 1000.0
    }
}
