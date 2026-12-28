package app.openhikes.watch

import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.model.WatchWalkTransfer
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WatchWalkInboxTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var now = 1_767_225_600_000L
    private val inbox by lazy { WatchWalkInbox(folder.root) { now } }
    private val byteCount = WatchWalkTransfer.CHUNK_BYTES * 2 + 100
    private val bytes = ByteArray(byteCount) { (it % 251).toByte() }
    private val offer = WatchWalkOffer("walk-1", "a".repeat(64), byteCount, 3)

    private fun chunk(index: Int, of: WatchWalkOffer = offer): WatchWalkChunk {
        val start = index * WatchWalkTransfer.CHUNK_BYTES
        val size = WatchWalkTransfer.chunkSize(of.byteCount, index)
        return WatchWalkChunk(of.walkId, of.digest, of.byteCount, index, bytes.copyOfRange(start, start + size))
    }

    private fun stagingFiles(): List<File> = File(folder.root, "staging").listFiles().orEmpty().toList()

    @Test
    fun aWalkNeverSeenHasNoChunks() {
        assertThat(inbox.stagedChunks(offer)).isEqualTo(0)
        assertThat(inbox.read(offer)).isNull()
    }

    @Test
    fun chunksCountAsTheyArriveAndTheWalkReadsOnceWhole() {
        assertThat(inbox.append(chunk(0))).isTrue()
        assertThat(inbox.stagedChunks(offer)).isEqualTo(1)
        assertThat(inbox.read(offer)).isNull()

        inbox.append(chunk(1))
        inbox.append(chunk(2))

        assertThat(inbox.stagedChunks(offer)).isEqualTo(3)
        assertThat(inbox.read(offer)).isEqualTo(bytes)
    }

    @Test
    fun aChunkTornByADyingProcessIsCutOffAndAskedForAgain() {
        inbox.append(chunk(0))
        stagingFiles().single().appendBytes(ByteArray(100))

        assertThat(inbox.stagedChunks(offer)).isEqualTo(1)
        assertThat(stagingFiles().single().length()).isEqualTo(WatchWalkTransfer.CHUNK_BYTES.toLong())
    }

    @Test
    fun anotherVersionOfTheWalkIsLetGo() {
        val older = offer.copy(digest = "b".repeat(64))
        inbox.append(chunk(0, older))

        assertThat(inbox.stagedChunks(offer)).isEqualTo(0)
        assertThat(stagingFiles()).isEmpty()
    }

    @Test
    fun aTransferTheWatchStoppedOfferingIsLetGoAfterAMonth() {
        val abandoned = WatchWalkOffer("walk-2", "c".repeat(64), byteCount, 3)
        inbox.append(chunk(0, abandoned))
        stagingFiles().single().setLastModified(now)
        now += TimeUnit.DAYS.toMillis(31)

        inbox.stagedChunks(offer)

        assertThat(stagingFiles()).isEmpty()
    }

    @Test
    fun offeringTheSameWalkAfterThirtyDaysStartsOver() {
        inbox.append(chunk(0))
        assertThat(stagingFiles().single().setLastModified(now)).isTrue()
        now += TimeUnit.DAYS.toMillis(30)

        assertThat(inbox.stagedChunks(offer)).isEqualTo(0)
        assertThat(stagingFiles()).isEmpty()
    }

    @Test
    fun aRecentTransferOfAnotherWalkIsKept() {
        val other = WatchWalkOffer("walk-1-extra", "c".repeat(64), byteCount, 3)
        inbox.append(chunk(0, other))
        stagingFiles().single().setLastModified(now)

        inbox.stagedChunks(offer)

        assertThat(inbox.stagedChunks(other)).isEqualTo(1)
    }

    @Test
    fun discardingStartsTheWalkOver() {
        inbox.append(chunk(0))

        inbox.discard(offer)

        assertThat(inbox.stagedChunks(offer)).isEqualTo(0)
    }

    @Test
    fun aStoredVersionIsRememberedForGoodAndOnlyThatVersion() {
        val other = "b".repeat(64)
        assertThat(inbox.hasStored("walk-1", offer.digest)).isFalse()

        assertThat(inbox.markStored("walk-1", offer.digest)).isTrue()
        assertThat(inbox.markStored("walk-1", offer.digest)).isTrue()

        assertThat(WatchWalkInbox(folder.root) { now }.hasStored("walk-1", offer.digest)).isTrue()
        assertThat(inbox.hasStored("walk-1", other)).isFalse()
        assertThat(inbox.hasStored("walk-2", offer.digest)).isFalse()
    }

    @Test
    fun aBegunSaveIsRememberedUntilItIsNotedOrForgotten() {
        assertThat(inbox.beginStoring("walk-1", offer.digest, "hike-1")).isTrue()
        assertThat(inbox.beginStoring("walk-2", offer.digest, "hike-2")).isTrue()

        assertThat(WatchWalkInbox(folder.root) { now }.pendingStores()).containsExactly(
            WatchWalkInbox.PendingStore("walk-1", offer.digest, "hike-1"),
            WatchWalkInbox.PendingStore("walk-2", offer.digest, "hike-2")
        )

        inbox.markStored("walk-1", offer.digest)
        inbox.forgetStoring("walk-2", offer.digest)

        assertThat(inbox.pendingStores()).isEmpty()
        assertThat(inbox.hasStored("walk-1", offer.digest)).isTrue()
        assertThat(inbox.hasStored("walk-2", offer.digest)).isFalse()
    }
}
