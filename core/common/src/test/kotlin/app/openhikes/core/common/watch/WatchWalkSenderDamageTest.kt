package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchWalkRetrySituation
import app.openhikes.core.model.WatchWalkTransfer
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
    fun damageIsVisibleOfflineAndRetryAfterDisconnectKeepsDiscardAvailable() = runTest {
        phone.nearby = false
        val sender = fixture.started(this)
        sender.reload()
        val digest = sender.waiting.value.rejectedVersions.getValue("damaged")
        assertThat(sender.waiting.value.unsendableIds).containsExactly("damaged")
        phone.nearby = true
        sender.send()
        runCurrent()
        phone.nearby = false
        sender.retryRejected().join()
        runCurrent()

        assertThat(sender.waiting.value.discardTarget).isEqualTo("damaged")
        assertThat(sender.waiting.value.unsendableIds).containsExactly("damaged")
        sender.discardRejected("damaged", digest).join()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aNewPhoneRejectionOfARepairWithTheSameIdAndStartDoesNotAuthorizeAnOldDiscard() = runTest {
        val sender = fixture.started(this)
        sender.reload()
        val digest = sender.waiting.value.rejectedVersions.getValue("damaged")
        val repaired = WatchWalkFixtures.walk(id = "damaged", startedAt = WatchWalkFixtures.START_MILLIS - 1L)
        outbox.put(repaired)
        phone.verdict = { fixture.rejected(it, 7L) }
        sender.send()
        runCurrent()

        assertThat(sender.waiting.value.unsendableIds).isEmpty()
        val current = sender.waiting.value.rejectedVersions.getValue("damaged")
        assertThat(current).isNotEqualTo(digest)
        sender.discardRejected("damaged", digest).join()
        assertThat(outbox.walk("damaged")).isEqualTo(repaired)
        sender.discardRejected("damaged", current).join()
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun receiptsDoNotRehashAnOversizedFileAndAnOfflineRetryRechecksItsBytes() = runTest {
        val bytes = ByteArray(WatchWalkTransfer.MAX_WALK_BYTES + 1)
        outbox.putRaw("damaged", 1L, bytes)
        repeat(5) { outbox.put(WatchWalkFixtures.walk(id = "healthy-$it")) }
        var reads = 0
        outbox.onRead = { if (it == "damaged") reads += 1 }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()

        assertThat(phone.stored).hasSize(6)
        assertThat(reads).isEqualTo(1)
        val digest = sender.waiting.value.rejectedVersions.getValue("damaged")
        sender.recordingEnded()
        runCurrent()
        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.NOTHING_TO_OFFER)
        assertThat(reads).isEqualTo(1)

        bytes[bytes.lastIndex] = 1
        phone.nearby = false
        sender.retryRejected().join()
        runCurrent()
        assertThat(reads).isEqualTo(2)
        assertThat(sender.waiting.value.rejectedVersions.getValue("damaged")).isNotEqualTo(digest)
        sender.discardRejected("damaged", digest).join()
        assertThat(outbox.walkIds).containsExactly("damaged")
    }

    @Test
    fun aStaleMarkerCannotBlockDiscardOrForceRepeatedReadsWhenStorageIsFull() = runTest {
        val sender = fixture.started(this)
        sender.reload()
        val empty = outbox.rejection("damaged")
        val bytes = ByteArray(WatchWalkTransfer.MAX_WALK_BYTES + 1)
        outbox.putRaw("damaged", WatchWalkFixtures.START_MILLIS - 1L, bytes)
        outbox.failWrites = true
        var reads = 0
        outbox.onRead = { if (it == "damaged") reads += 1 }
        sender.reload()
        val oversized = sender.waiting.value.rejectedVersions.getValue("damaged")
        assertThat(oversized.digest).isNotEqualTo(checkNotNull(empty).digest)
        assertThat(outbox.rejection("damaged")).isEqualTo(empty)

        sender.reload()
        sender.discardRejected("damaged", oversized).join()
        assertThat(outbox.walkIds).containsExactly("walk-1")
        assertThat(reads).isEqualTo(1)
    }

    @Test
    fun automaticChecksReadChangedSizesAndDiscardRechecksEvenAnUnchangedSize() = runTest {
        val sender = fixture.started(this)
        sender.reload()
        val empty = sender.waiting.value.rejectedVersions.getValue("damaged")
        val bytes = ByteArray(WatchWalkTransfer.MAX_WALK_BYTES + 1)
        outbox.putRaw("damaged", WatchWalkFixtures.START_MILLIS - 1L, bytes)
        sender.recordingEnded()
        runCurrent()

        val oversized = sender.waiting.value.rejectedVersions.getValue("damaged")
        assertThat(oversized).isNotEqualTo(empty)
        bytes[bytes.lastIndex] = 1
        sender.discardRejected("damaged", oversized).join()
        assertThat(outbox.walkIds).containsExactly("damaged")
        val changed = sender.waiting.value.rejectedVersions.getValue("damaged")
        assertThat(changed).isNotEqualTo(oversized)
        sender.discardRejected("damaged", changed).join()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun keptClearsLocalDamageForBothTheSavedWalkAndARepairMovedHomeByTheSave() = runTest {
        outbox.putRaw("another", 1L, byteArrayOf())
        val sender = fixture.started(this)
        sender.reload()
        assertThat(sender.waiting.value.unsendableIds).containsExactly("damaged", "another")

        val rescued = WatchWalkFixtures.walk(id = "another")
        outbox.putRaw("damaged", 1L, WatchWalkCodec.encode(rescued))
        val kept = outbox.put(WatchWalkFixtures.walk(id = "damaged"))
        sender.kept(kept)

        assertThat(sender.waiting.value.rejectedIds).isEmpty()
        assertThat(outbox.walk("another")).isEqualTo(rescued)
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
        restarted.discardRejected("damaged", restarted.waiting.value.rejectedVersions.getValue("damaged")).join()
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
        sender.discardRejected("damaged", sender.waiting.value.rejectedVersions.getValue("damaged")).join()
        assertThat(outbox.walk("damaged")).isEqualTo(repaired)
        assertThat(sender.waiting.value.unsendableIds).isEmpty()

        phone.verdict = null
        sender.send()
        runCurrent()
        assertThat(phone.stored.keys).containsExactly("damaged", "walk-1", "later").inOrder()
    }
}
