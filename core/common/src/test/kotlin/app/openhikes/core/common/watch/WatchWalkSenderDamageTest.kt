package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchWalkRetrySituation
import app.openhikes.core.testing.WatchWalkFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkSenderDamageTest {
    private val fixture = WatchWalkSenderFixture()
    private val outbox = fixture.outbox
    private val phone = fixture.phone

    init {
        outbox.putRaw("damaged", WatchWalkFixtures.START_MILLIS - 1L, byteArrayOf())
        outbox.put(WatchWalkFixtures.walk())
    }

    @Test
    fun aManualSendKeepsTheDamagedWalkForConfirmedDiscardAndDeliversTheNext() = runTest {
        val sender = fixture.started(this)
        sender.send()
        runCurrent()

        assertThat(phone.stored.keys).containsExactly("walk-1")
        assertThat(phone.paths).containsExactly(WatchLinkPaths.WALK_OFFER, WatchLinkPaths.WALK_CHUNK).inOrder()
        assertThat(outbox.read("damaged")).isEqualTo(byteArrayOf())
        assertThat(sender.waiting.value.unsendableIds).containsExactly("damaged")
        assertThat(sender.waiting.value.storedIds).containsExactly("walk-1")
        assertThat(fixture.retries.isArmed).isFalse()

        val restarted = fixture.started(this)
        restarted.reload()
        assertThat(restarted.waiting.value.discardTarget).isEqualTo("damaged")
        restarted.discardRejected("damaged").join()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun anAutomaticAttemptChecksForRecordingAndDeliversTheHealthyWalkWhenIdle() = runTest {
        val sender = fixture.started(this)
        fixture.recording = true
        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.RECORDING)
        assertThat(phone.paths).isEmpty()

        fixture.recording = false
        assertThat(sender.retryInBackground().triesAgain).isFalse()
        assertThat(phone.stored.keys).containsExactly("walk-1")
        assertThat(outbox.walkIds).containsExactly("damaged")
        assertThat(sender.waiting.value.unsendableIds).containsExactly("damaged")
    }

    @Test
    fun aTemporaryPhoneFailureStillEndsTheRoundAndARepairSurvivesAStaleDiscard() = runTest {
        outbox.put(WatchWalkFixtures.walk(id = "later", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        phone.verdict = { if (it.id == "walk-1") fixture.unavailable(it) else null }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        assertThat(phone.stored).isEmpty()
        assertThat(sender.waiting.value.discardTarget).isEqualTo("damaged")

        val repaired = WatchWalkFixtures.walk(id = "damaged")
        outbox.put(repaired)
        sender.discardRejected("damaged").join()
        assertThat(outbox.walk("damaged")).isEqualTo(repaired)
        assertThat(sender.waiting.value.unsendableIds).isEmpty()

        phone.verdict = null
        sender.send()
        runCurrent()
        assertThat(phone.stored.keys).containsExactly("damaged", "walk-1", "later").inOrder()
    }
}
