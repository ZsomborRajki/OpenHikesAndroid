package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchCommandWaitTest {
    private fun outcome(commandId: String, refusal: WatchCommandRefusal? = null) = WatchCommandOutcome(
        commandId = commandId,
        recording = WatchPhoneRecording(state = WatchPhoneRecordingState.PAUSED, updatedAtEpochMillis = 5_000L),
        refusal = refusal
    )

    @Test
    fun aSecondPressWaitsWhileTheFirstIsUnanswered() {
        val (pausing, command) = checkNotNull(
            WatchCommandWait().press(WatchRecordingAction.PAUSE, id = "a", recordingToken = null)
        )

        assertThat(command).isEqualTo(WatchRecordingCommand(id = "a", action = WatchRecordingAction.PAUSE))
        assertThat(pausing.pendingAction).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(pausing.press(WatchRecordingAction.STOP, id = "b", recordingToken = null)).isNull()
    }

    @Test
    fun onlyTheAnswerToTheWaitingPressEndsTheWait() {
        val (first, _) = checkNotNull(
            WatchCommandWait().press(WatchRecordingAction.PAUSE, id = "a", recordingToken = null)
        )
        val answeredFirst = first.receive(WatchCommandAnswer.Answered(outcome("a")))
        val (second, _) = checkNotNull(answeredFirst.press(WatchRecordingAction.STOP, id = "b", recordingToken = null))

        val late = second.receive(
            WatchCommandAnswer.Answered(outcome("a", WatchCommandRefusal.BUSY_FINISHING))
        )

        assertThat(late).isEqualTo(second)
        assertThat(late.refusal).isNull()
        val answered = late.receive(WatchCommandAnswer.Answered(outcome("b", WatchCommandRefusal.FINISH_ON_PHONE)))
        assertThat(answered.pending).isNull()
        assertThat(answered.refusal).isEqualTo(WatchCommandRefusal.FINISH_ON_PHONE)
    }

    @Test
    fun anUndeliveredPressSaysThePhoneIsUnreachableAndARepressClearsIt() {
        val (waiting, _) = checkNotNull(
            WatchCommandWait().press(WatchRecordingAction.RESUME, id = "a", recordingToken = null)
        )

        val undelivered = waiting.receive(WatchCommandAnswer.Undelivered("a"))

        assertThat(undelivered.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
        assertThat(
            checkNotNull(undelivered.press(WatchRecordingAction.RESUME, id = "b", recordingToken = null)).first.refusal
        ).isNull()
        assertThat(undelivered.acknowledgeRefusal().refusal).isNull()
    }

    @Test
    fun theSameRefusalOfTwoPressesIsToldApart() {
        val refusals = listOf("a", "b").map { id ->
            val (waiting, _) = checkNotNull(
                WatchCommandWait().press(WatchRecordingAction.PAUSE, id = id, recordingToken = null)
            )
            waiting.receive(WatchCommandAnswer.Undelivered(id))
        }

        assertThat(refusals.map { it.refusal }.distinct()).containsExactly(WatchCommandRefusal.PHONE_UNREACHABLE)
        assertThat(refusals.map { it.refusedCommandId }).containsExactly("a", "b").inOrder()
        assertThat(refusals.last().acknowledgeRefusal()).isEqualTo(WatchCommandWait())
    }

    @Test
    fun losingThePhoneFreesTheButtons() {
        val (waiting, _) = checkNotNull(
            WatchCommandWait().press(WatchRecordingAction.STOP, id = "a", recordingToken = null)
        )

        assertThat(waiting.phoneLost().pending).isNull()
    }

    @Test
    fun anUndeliveredAnswerKeepsTheReadingThePhoneLastSent() {
        val held = WatchPhoneRecording(state = WatchPhoneRecordingState.RECORDING, updatedAtEpochMillis = 1_000L)

        assertThat(WatchCommandAnswer.Undelivered("a").reading(holding = held)).isSameInstanceAs(held)
        assertThat(WatchCommandAnswer.Answered(outcome("a")).reading(holding = held).state)
            .isEqualTo(WatchPhoneRecordingState.PAUSED)
    }

    @Test
    fun aStaleTapSaysSoUnlessAPressIsWaiting() {
        assertThat(WatchCommandWait().staleTap().refusal).isEqualTo(WatchCommandRefusal.STALE_BUTTON)
        val (waiting, _) = checkNotNull(
            WatchCommandWait().press(WatchRecordingAction.PAUSE, id = "a", recordingToken = "s")
        )
        assertThat(waiting.staleTap()).isEqualTo(waiting)
    }

    @Test
    fun thePhoneNeverSendsTheWatchsOwnRefusal() {
        assertThat(WatchCommandRefusal.PHONE_UNREACHABLE.wireKey).isNull()
        assertThat(WatchCommandRefusal.STALE_BUTTON.wireKey).isNull()
        WatchCommandRefusal.entries.mapNotNull { it.wireKey }.forEach { key ->
            assertThat(WatchCommandRefusal.fromWireKey(key)?.wireKey).isEqualTo(key)
        }
        assertThat(WatchCommandRefusal.fromWireKey("null")).isNull()
    }
}
