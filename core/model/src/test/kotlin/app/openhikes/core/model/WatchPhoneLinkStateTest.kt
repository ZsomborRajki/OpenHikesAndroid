package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchPhoneLinkStateTest {
    private fun reading(state: WatchPhoneRecordingState = WatchPhoneRecordingState.RECORDING, at: Long = 1_000L) =
        WatchPhoneRecording(state = state, elapsedSeconds = 120.0, distanceMeters = 400.0, updatedAtEpochMillis = at)

    @Test
    fun aColdWatchChecksUntilThePhoneAnswersOrStaysSilent() {
        val checking = WatchPhoneLinkState().checking(0L)

        assertThat(WatchPhoneLinkState().display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
        assertThat(checking.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
        assertThat(checking.silent(0L).display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        assertThat(checking.received(WatchPhoneRecording.idle(5L), 10L).display)
            .isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun anActiveReadingIsShownWithPauseOrResumeFirst() {
        val recording = WatchPhoneLinkState().checking(0L).received(reading(), atMonotonicMillis = 10L)
        val display = recording.display as WatchPhoneRecordingDisplay.Active

        assertThat(display.primaryAction).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(display.acceptsPresses).isTrue()
        assertThat(display.held.receivedAtMonotonicMillis).isEqualTo(10L)

        val paused = recording.received(reading(WatchPhoneRecordingState.PAUSED, at = 2_000L), 20L)
        assertThat((paused.display as WatchPhoneRecordingDisplay.Active).primaryAction)
            .isEqualTo(WatchRecordingAction.RESUME)
    }

    @Test
    fun aStaleReadingKeepsTheHeldOneAndItsArrivalTime() {
        val held = WatchPhoneLinkState().received(reading(at = 2_000L), atMonotonicMillis = 10L)

        val crossed = held.received(reading(WatchPhoneRecordingState.PAUSED, at = 1_000L), atMonotonicMillis = 30L)

        assertThat(crossed.held).isSameInstanceAs(held.held)
    }

    @Test
    fun aPendingPressDisablesTheButtonsUntilItsAnswerLands() {
        val held = WatchPhoneLinkState().received(reading(), 10L)
        val (wait, command) = checkNotNull(held.wait.press(WatchRecordingAction.PAUSE, id = "p", recordingToken = null))
        val pressed = held.copy(wait = wait)

        assertThat((pressed.display as WatchPhoneRecordingDisplay.Active).acceptsPresses).isFalse()

        val answered = pressed.answered(
            WatchCommandAnswer.Answered(
                WatchCommandOutcome(command.id, reading(WatchPhoneRecordingState.PAUSED, at = 3_000L))
            ),
            atMonotonicMillis = 40L
        )
        val display = answered.display as WatchPhoneRecordingDisplay.Active
        assertThat(display.isPaused).isTrue()
        assertThat(display.acceptsPresses).isTrue()
    }

    @Test
    fun anUndeliveredPressKeepsTheRunningHikeOnScreen() {
        val held = WatchPhoneLinkState().received(reading(), 10L)
        val (wait, command) = checkNotNull(held.wait.press(WatchRecordingAction.STOP, id = "s", recordingToken = null))

        val undelivered = held.copy(wait = wait).answered(WatchCommandAnswer.Undelivered(command.id), 50L)

        assertThat(undelivered.display).isInstanceOf(WatchPhoneRecordingDisplay.Active::class.java)
        assertThat(undelivered.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
    }

    @Test
    fun losingThePhoneDropsTheReadingAndFreesTheButtons() {
        val held = WatchPhoneLinkState().received(reading(), 10L)
        val (wait, _) = checkNotNull(held.wait.press(WatchRecordingAction.PAUSE, id = "p", recordingToken = null))

        val lost = held.copy(wait = wait).phoneLost()

        assertThat(lost.display).isEqualTo(WatchPhoneRecordingDisplay.OutOfReach)
        assertThat(lost.held).isNull()
        assertThat(lost.wait.pending).isNull()
        assertThat(lost.isAwaitingAnswer).isFalse()
    }

    @Test
    fun askedAgainThePhonesLastAnswerStaysUntilTheNextOneReplacesIt() {
        val silent = WatchPhoneLinkState().checking(0L).silent(5_000L)
        val idle = WatchPhoneLinkState().checking(0L).received(WatchPhoneRecording.idle(1L), 5_000L)

        listOf(silent, idle).forEach { settled ->
            assertThat(settled.isAwaitingAnswer).isFalse()

            val askedAgain = settled.checking(60_000L)
            assertThat(askedAgain.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
            assertThat(askedAgain.isAwaitingAnswer).isTrue()

            val stillSilent = askedAgain.silent(65_000L)
            assertThat(stillSilent.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
            assertThat(stillSilent.isAwaitingAnswer).isFalse()

            val recording = askedAgain.received(reading(), 61_000L)
            assertThat(recording.display).isInstanceOf(WatchPhoneRecordingDisplay.Active::class.java)
            assertThat(recording.isAwaitingAnswer).isFalse()
        }
    }

    @Test
    fun anAnswerIsGoneByForAsLongAsAReadingIsBelievedThenAnAskChecks() {
        val settled = WatchPhoneLinkState().checking(0L).silent(5_000L)
        val lastMillis = 5_000L + HeldPhoneRecording.EXPIRY_MILLIS - 1

        assertThat(WatchPhoneLinkState().isSettledAt(0L)).isFalse()
        assertThat(settled.isSettledAt(lastMillis)).isTrue()
        assertThat(settled.checking(lastMillis).display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        assertThat(settled.isSettledAt(lastMillis + 1)).isFalse()
        assertThat(settled.checking(lastMillis + 1).display).isEqualTo(WatchPhoneRecordingDisplay.Checking)

        // Nor is an old reading held on to when the timer that lets it go is late, as on a watch that slept.
        val held = WatchPhoneLinkState().received(reading(), 5_000L)
        assertThat(held.checking(lastMillis + 1).display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
    }

    @Test
    fun outOfReachStaysWhileThePhoneIsLookedForAndEndsOnceItIsFound() {
        val lost = WatchPhoneLinkState().phoneLost()

        val looking = lost.checking(HeldPhoneRecording.EXPIRY_MILLIS * 2)
        assertThat(looking.display).isEqualTo(WatchPhoneRecordingDisplay.OutOfReach)
        assertThat(looking.isAwaitingAnswer).isTrue()

        val found = looking.phoneFound()
        assertThat(found.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
        assertThat(found.isAwaitingAnswer).isTrue()
        assertThat(found.silent(0L).display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun aHikeHeldOutlastsASilenceUntilItsReadingExpires() {
        val held = WatchPhoneLinkState().received(reading(), 0L)

        val unanswered = held.checking(60_000L).silent(65_000L)
        assertThat(unanswered.display).isInstanceOf(WatchPhoneRecordingDisplay.Active::class.java)

        val expired = unanswered.expiredAt(HeldPhoneRecording.EXPIRY_MILLIS)
        assertThat(expired.checking(HeldPhoneRecording.EXPIRY_MILLIS).display)
            .isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun aReadingOlderThanTheOneHeldAnswersNoAsk() {
        val settled = WatchPhoneLinkState().received(WatchPhoneRecording.idle(2_000L), 10L)

        val late = settled.checking(20L).received(WatchPhoneRecording.idle(1_000L), 30L)

        assertThat(late.isAwaitingAnswer).isTrue()
        assertThat(late.answeredAtMonotonicMillis).isEqualTo(10L)
    }

    @Test
    fun aSilenceNobodyWaitsForChangesNothing() {
        val lost = WatchPhoneLinkState().checking(0L).phoneLost()

        assertThat(lost.silent(5_000L)).isSameInstanceAs(lost)
    }

    @Test
    fun aReadingThePhoneStoppedRenewingIsLetGo() {
        val held = WatchPhoneLinkState().received(reading(), atMonotonicMillis = 0L)

        assertThat(held.expiredAt(HeldPhoneRecording.EXPIRY_MILLIS - 1)).isSameInstanceAs(held)
        assertThat(held.expiredAt(HeldPhoneRecording.EXPIRY_MILLIS).display)
            .isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun aHoldContinuesOnlyWhileTheSameRecordingStaysHeld() {
        fun named(token: String?, at: Long, state: WatchPhoneRecordingState = WatchPhoneRecordingState.RECORDING) =
            reading(state, at).copy(recordingToken = token)
        val a = WatchPhoneLinkState().received(named("a", 1_000L), atMonotonicMillis = 10L)

        val updated = a.received(named("a", 2_000L, WatchPhoneRecordingState.PAUSED), atMonotonicMillis = 20L)
        assertThat(updated.held?.heldSinceMonotonicMillis).isEqualTo(10L)

        assertThat(updated.received(named("b", 3_000L), 30L).held?.heldSinceMonotonicMillis).isEqualTo(30L)
        assertThat(updated.phoneLost().received(named("a", 3_000L), 30L).held?.heldSinceMonotonicMillis)
            .isEqualTo(30L)
        assertThat(
            updated.received(named(null, 3_000L, WatchPhoneRecordingState.IDLE), 30L)
                .received(named("a", 4_000L), 40L).held?.heldSinceMonotonicMillis
        ).isEqualTo(40L)
        assertThat(
            updated.expiredAt(20L + HeldPhoneRecording.EXPIRY_MILLIS)
                .received(named("a", 3_000L), 50L).held?.heldSinceMonotonicMillis
        ).isEqualTo(50L)
        assertThat(
            WatchPhoneLinkState().received(named(null, 1_000L), 10L)
                .received(named(null, 2_000L), 20L).held?.heldSinceMonotonicMillis
        ).isEqualTo(20L)
    }
}
