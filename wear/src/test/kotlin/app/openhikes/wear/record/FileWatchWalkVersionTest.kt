package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import app.openhikes.core.model.WatchWalkTransfer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import com.google.common.truth.Truth.assertThat
import java.io.RandomAccessFile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FileWatchWalkVersionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val outbox by lazy { FileWatchWalkOutbox(folder.root) }
    private val full = WatchRecordingFixtures.walk(id = "x")
    private val empty = WatchWalkCodec.digest(byteArrayOf())
    private val stored = mutableListOf<String>()

    private fun TestScope.sender(beforeReceipt: () -> Unit = {}): WatchWalkSender {
        lateinit var sender: WatchWalkSender
        val phone = object : WearableMessageLink by FakeWearableMessageLink() {
            override suspend fun nearbyPeers(capability: String) = listOf("phone")

            override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
                val offer = checkNotNull(WatchWalkTransferCodec.decodeOffer(payload))
                stored += offer.walkId
                beforeReceipt()
                val answer = WatchWalkAnswer.Stored(offer.walkId, offer.digest)
                sender.receive(
                    WearableMessage(nodeId, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
                )
                return true
            }
        }
        sender = WatchWalkSender(
            phone,
            FileWatchWalkOutbox(folder.root),
            FakeWatchWalkRetryScheduler(),
            { false },
            1L,
            StandardTestDispatcher(testScheduler),
            backgroundScope
        )
        sender.hold(WatchQueueHold.None)
        return sender
    }

    @Test
    fun repeatedConfirmationCannotDiscardIdenticalBytesUnderAnotherNameEvenAfterRestart() = runTest {
        folder.newFile("1_x.walk")
        val second = folder.newFile("2_x.walk")
        val firstSender = sender()
        firstSender.reload()
        val first = firstSender.waiting.value.rejectedVersions.getValue("x")
        firstSender.discardRejected("x", first).join()
        firstSender.discardRejected("x", first).join()

        val restarted = sender()
        restarted.reload()
        restarted.discardRejected("x", first).join()
        val next = restarted.waiting.value.rejectedVersions.getValue("x")
        assertThat(next.digest).isEqualTo(first.digest)
        assertThat(next.entryKey).isEqualTo(second.name)
        assertThat(outbox.removeIfUnchanged("x", first)).isFalse()
        assertThat(second.exists()).isTrue()
        restarted.discardRejected("x", next).join()
        assertThat(folder.root.list()!!.toList()).isEmpty()
    }

    @Test
    fun aReceiptCannotRemoveOrHideAnIdenticalFileThatReplacedTheOffer() = runTest {
        val original = folder.newFile("1_x.walk")
        original.writeBytes(WatchWalkCodec.encode(full))
        val sender = sender { check(original.renameTo(original.resolveSibling("2_x.walk"))) }
        sender.send()
        runCurrent()

        assertThat(stored).containsExactly("x")
        assertThat(sender.waiting.value.waitingIds).containsExactly("x")
        assertThat(sender.waiting.value.storedIds).isEmpty()
        assertThat(outbox.waiting().single().startedAtEpochMillis).isEqualTo(2L)
    }

    @Test
    fun aSaveWhoseDestinationIsOccupiedByAnotherVersionGetsAStableAlternateId() {
        val earlier = folder.newFile("1_x.walk")
        val target = folder.newFile("${full.startedAtEpochMillis}_x.walk")
        val length = WatchWalkTransfer.MAX_WALK_BYTES + 1L
        RandomAccessFile(target, "rw").use { it.setLength(length) }

        val id = outbox.put(full)
        assertThat(id).isNotEqualTo("x")
        assertThat(FileWatchWalkOutbox(folder.root).put(full)).isEqualTo(id)
        assertThat(outbox.read(id)).isEqualTo(WatchWalkCodec.encode(full.copy(id = id)))
        assertThat(earlier.exists()).isTrue()
        assertThat(target.length()).isEqualTo(length)
    }

    @Test
    fun extendingAndSendingTheHealthyFilePreservesIndependentMarkersAcrossRestarts() {
        folder.newFile("1_x.walk")
        val rejection = WatchWalkRejection(empty, null, 1L)
        val count = WatchWalkRetryCount(empty, 3)
        outbox.markRejected("x", rejection)
        outbox.markRetryCount("x", count)
        val prefix = full.copy(points = full.points.take(5), endedAtEpochMillis = full.points[4].timestampEpochMillis)
        folder.newFile("${full.startedAtEpochMillis}_x.walk").writeBytes(WatchWalkCodec.encode(prefix))
        val old = outbox.readForTransfer("x")!!.version
        outbox.put(full)
        val version = outbox.readForTransfer("x")!!.version
        outbox.markRejected("x", WatchWalkRejection(version.digest, 7L, 1L))
        outbox.markRetryCount("x", WatchWalkRetryCount(version.digest, 1))

        outbox.markRejected("x", WatchWalkRejection(old.digest, 5L, 1L), old.entryKey)
        outbox.markRetryCount("x", WatchWalkRetryCount(old.digest, 2), old.entryKey)

        val reopened = FileWatchWalkOutbox(folder.root)
        assertThat(reopened.retryCount("x")?.attempts).isEqualTo(1)
        assertThat(reopened.rejection("x")?.phoneVersion).isEqualTo(7L)
        assertThat(reopened.removeIfUnchanged("x", version)).isTrue()
        assertThat(reopened.retryCount("x")).isEqualTo(count)
        assertThat(reopened.rejection("x")).isEqualTo(rejection)
        reopened.remove("x")
        assertThat(folder.root.list()!!.toList()).isEmpty()
    }

    @Test
    fun legacyMarkersFollowTheirDigestThroughAnotherVersionsRetryAndRemoval() {
        folder.newFile("1_x.walk")
        folder.newFile("x.rejected").writeText("$empty\nlocal\n1")
        folder.newFile("x.retries").writeText("$empty\n3")
        folder.newFile("2_x.walk").writeBytes(WatchWalkCodec.encode(full))
        val version = outbox.readForTransfer("x")!!.version
        assertThat(outbox.rejection("x")).isNull()
        outbox.markRetryCount("x", WatchWalkRetryCount(version.digest, 1))
        outbox.clearRejection("x")
        assertThat(outbox.removeIfUnchanged("x", version)).isTrue()

        val reopened = FileWatchWalkOutbox(folder.root)
        assertThat(reopened.rejection("x")).isEqualTo(WatchWalkRejection(empty, null, 1L))
        assertThat(reopened.retryCount("x")).isEqualTo(WatchWalkRetryCount(empty, 3))
        reopened.remove("x")
        assertThat(folder.root.list()!!.toList()).isEmpty()
    }

    @Test
    fun anUnreadableDuplicateStaysVisibleAndDoesNotBlockAnotherId() = runTest {
        val unreadable = folder.newFolder("1_x.walk")
        val sibling = folder.newFile("2_x.walk")
        sibling.writeBytes(WatchWalkCodec.encode(full))
        outbox.put(full.copy(id = "healthy"))
        val sender = sender()
        sender.send()
        runCurrent()

        assertThat(stored).containsExactly("healthy")
        outbox.put(full.copy(id = "automatic"))
        sender.retryInBackground()
        assertThat(stored).containsExactly("healthy", "automatic").inOrder()
        assertThat(sender.waiting.value.waitingIds).containsExactly("x")
        assertThat(unreadable.exists()).isTrue()
        assertThat(sibling.exists()).isTrue()
    }
}
