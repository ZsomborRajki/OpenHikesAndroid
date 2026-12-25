package app.openhikes.wear.record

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
 * - **on the phone:** as the watch's mirror of it holds ([PhoneRecordingRepository]), and when this
 *   process has not heard (one started for the background retry, or for the phone coming back in
 *   reach), as the phone answers when asked, as Start asks it. A phone that records always answers,
 *   since its recorder keeps its app running; silence means none. The ask is the one the app on
 *   screen makes, so a phone that records sends its figures for the minute and a half the ask lets
 *   it, which costs less than the walk it keeps from going. Once heard, later checks in the same
 *   round read the mirror without asking again.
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
    private val phone: PhoneRecordingRepository
) : WatchWalkRecordingCheck {
    override fun mayBeRecording(): Boolean {
        if (recorder.get().state.value.needsService) return true
        val known = phone.state.value
        return known.isAwaitingAnswer || known.display != WatchPhoneRecordingDisplay.NotRecording
    }

    override suspend fun refreshIfUnknown() {
        if (recorder.get().state.value.needsService) return
        val known = phone.state.value
        when {
            // Not heard in this process, or heard of as gone while the link has it in reach.
            known.display == WatchPhoneRecordingDisplay.Checking ||
                known.display == WatchPhoneRecordingDisplay.OutOfReach -> phone.requestReading().join()
            known.isAwaitingAnswer -> phone.requestReadingIfQuiet()
        }
        phone.awaitAnswer(PHONE_ANSWER_MILLIS)
    }

    private companion object {
        /** The phone's silence that reads as nothing recording, and a second to spare. */
        const val PHONE_ANSWER_MILLIS = PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1_000L
    }
}
