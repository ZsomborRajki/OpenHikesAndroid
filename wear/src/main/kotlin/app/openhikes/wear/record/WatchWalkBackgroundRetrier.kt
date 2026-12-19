package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.wear.link.PhoneRecordingRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The watch's background retry, one attempt at a time. */
fun interface WatchWalkRetryAttempt {
    /** Runs attempt [number], counted from 1: `true` when another should follow. */
    suspend fun attempt(number: Int): Boolean
}

/**
 * One attempt of the watch's background retry ([WatchWalkBackgroundRetry]), as
 * [WatchWalkRetryWorker] runs it, with the app's process perhaps started for it.
 *
 * It waits until the recorder has read its journal: until then the recorder holds every walk back,
 * since a journal left by a walk the process ended in may name one that must not go. Then it lets
 * [WatchWalkSender.retryInBackground] decide, telling it whether a recording is under way now:
 * - **on the watch:** a walk recording or paused, or a Start or Continue still waiting to hear from
 *   the phone ([needsService]);
 * - **on the phone:** as the watch's mirror of it holds ([PhoneRecordingRepository]), and when this
 *   process has not heard (one started for the attempt), as the phone answers when asked, as Start
 *   asks it. A phone that records always answers, since its recorder keeps its app running; silence
 *   means none. The ask is the one the app on screen makes, so a phone that records sends its
 *   figures for the minute and a half the ask lets it, which costs less than the walk it keeps from
 *   going.
 */
class WatchWalkBackgroundRetrier @Inject constructor(
    private val sender: WatchWalkSender,
    private val recorder: WatchRecorder,
    private val phone: PhoneRecordingRepository
) : WatchWalkRetryAttempt {
    override suspend fun attempt(number: Int): Boolean {
        if (!WatchWalkBackgroundRetry.mayAttempt(number)) return false
        recorder.load().join()
        val situation = sender.retryInBackground(::isRecording)
        return WatchWalkBackgroundRetry.triesAgain(number, situation)
    }

    private suspend fun isRecording(): Boolean = recorder.state.value.needsService || isPhoneRecording()

    private suspend fun isPhoneRecording(): Boolean {
        val known = phone.state.value.display
        if (known == WatchPhoneRecordingDisplay.Checking || known == WatchPhoneRecordingDisplay.OutOfReach) {
            // Not heard in this process, or heard of as gone while the link has it in reach.
            phone.requestReading().join()
            withTimeoutOrNull(PHONE_ANSWER_MILLIS) {
                phone.state.first { it.display != WatchPhoneRecordingDisplay.Checking }
            }
        }
        return phone.state.value.display is WatchPhoneRecordingDisplay.Active
    }

    private companion object {
        /** The phone's silence that reads as nothing recording, and a second to spare. */
        const val PHONE_ANSWER_MILLIS = PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1_000L
    }
}
