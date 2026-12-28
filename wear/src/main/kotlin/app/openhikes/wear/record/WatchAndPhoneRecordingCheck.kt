package app.openhikes.wear.record

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchWalkRecordingCheck
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.link.awaitAnswer
import javax.inject.Inject
import javax.inject.Provider

/**
 * Whether a hike is being recorded now, as the walk sender asks before each message of a round
 * nobody asked for ([WatchWalkRecordingCheck]):
 * - **on the watch:** a walk recording or paused, or a Start or Continue still waiting to hear from
 *   the phone ([WatchRecordingState.needsService]);
 * - **on the phone:** use the mirror ([PhoneRecordingRepository]) while its answer is fresh
 *   ([WatchPhoneLinkState.isSettledAt]). After expiry the display can show nothing recording even
 *   when a keepalive was missed. Ask again as Start does. A recording keeps the phone's app
 *   running to answer the request, so silence counts as idle.
 *
 * While an ask is out, whoever made it, the phone may be recording, though the mirror still holds
 * its last answer ([WatchPhoneLinkState.isAwaitingAnswer]): each check waits for the new one, and
 * one that does not come in time counts as recording. An ask always ends, by the phone's answer, its
 * silence, or its loss; one the link never finished is made again after a minute, so none holds the
 * walks back for good.
 *
 * The recorder comes through a [Provider]: it hands its walks to the sender, which asks this.
 */
class WatchAndPhoneRecordingCheck @Inject constructor(
    private val recorder: Provider<WatchRecorder>,
    private val phone: PhoneRecordingRepository,
    private val clock: OpenHikesClock
) : WatchWalkRecordingCheck {
    override fun mayBeRecording(): Boolean {
        if (recorder.get().state.value.needsService) return true
        val known = phone.state.value
        return known.isAwaitingAnswer ||
            !known.isSettledAt(clock.monotonicMillis()) ||
            known.display != WatchPhoneRecordingDisplay.NotRecording
    }

    override suspend fun refreshIfUnknown() {
        if (recorder.get().state.value.needsService) return
        val known = phone.state.value
        when {
            known.isAwaitingAnswer -> phone.requestReadingIfQuiet()
            // The sender found a nearby phone, so even a settled "out of reach" needs a new check.
            !known.isSettledAt(clock.monotonicMillis()) ||
                known.display == WatchPhoneRecordingDisplay.OutOfReach -> phone.requestReading().join()
        }
        phone.awaitAnswer(PHONE_ANSWER_MILLIS)
    }

    private companion object {
        /** The phone's silence that reads as nothing recording, and a second to spare. */
        const val PHONE_ANSWER_MILLIS = PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1_000L
    }
}
