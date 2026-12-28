package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.model.WatchWalkTransfer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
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

    private val offered = mutableListOf<String>()

    private fun TestScope.sender(refuse: String? = null, beforeReceipt: () -> Unit = {}): WatchWalkSender {
        lateinit var sender: WatchWalkSender
        val phone = object : WearableMessageLink by FakeWearableMessageLink() {
            override suspend fun nearbyPeers(capability: String) = listOf("phone")

            override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
                val offer = checkNotNull(WatchWalkTransferCodec.decodeOffer(payload))
                offered += offer.digest
                val answer = if (offer.digest == refuse) {
                    WatchWalkAnswer.Rejected(offer.walkId, offer.digest, 7L)
                } else {
                    stored += offer.walkId
                    beforeReceipt()
                    WatchWalkAnswer.Stored(offer.walkId, offer.digest)
                }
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
        outbox.clearRejections { it.phoneVersion != null }
        assertThat(outbox.removeIfUnchanged("x", version)).isTrue()

        val reopened = FileWatchWalkOutbox(folder.root)
        assertThat(reopened.rejection("x")).isEqualTo(WatchWalkRejection(empty, null, 1L))
        assertThat(reopened.retryCount("x")).isEqualTo(WatchWalkRetryCount(empty, 3))
        reopened.remove("x")
        assertThat(folder.root.list()!!.toList()).isEmpty()
    }

    @Test
    fun manualAndAutomaticRoundsSendReadableSiblingsAndKeepTheUnreadableEntry() = runTest {
        val unreadable = folder.newFolder("1_x.walk")
        val sibling = folder.newFile("2_x.walk")
        sibling.writeBytes(WatchWalkCodec.encode(full))
        outbox.put(full.copy(id = "healthy"))
        val sender = sender()
        sender.send()
        runCurrent()

        assertThat(stored).containsExactly("x", "healthy").inOrder()
        assertThat(sibling.exists()).isFalse()
        val automatic = folder.newFile("3_x.walk")
        automatic.writeBytes(WatchWalkCodec.encode(WatchRecordingFixtures.walk("x", points = 5)))
        sender.retryInBackground()
        assertThat(stored).containsExactly("x", "healthy", "x").inOrder()
        assertThat(sender.waiting.value.waitingIds).containsExactly("x")
        assertThat(unreadable.exists()).isTrue()
        assertThat(automatic.exists()).isFalse()
    }

    @Test
    fun aFailedSaveAndAnOutstandingReceiptPreserveARepairedSibling() = runTest {
        val unreadable = folder.newFolder("1_x.walk")
        val sibling = folder.newFile("2_x.walk")
        val prefix = WatchWalkCodec.encode(WatchRecordingFixtures.walk("x", points = 5))
        sibling.writeBytes(prefix)
        assertThat(runCatching { outbox.put(full) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        val sender = sender {
            check(unreadable.delete())
            unreadable.writeBytes(WatchWalkCodec.encode(full))
        }
        sender.send()
        runCurrent()

        assertThat(stored).containsExactly("x")
        assertThat(sender.waiting.value.waitingIds).containsExactly("x")
        assertThat(sibling.readBytes()).isEqualTo(prefix)
        assertThat(outbox.read("x")).isEqualTo(WatchWalkCodec.encode(full))
    }

    @Test
    fun aSameSizeRepairChangesWhichSiblingIsOfferedAndProtectsTheEarlierSelection() {
        val bytes = WatchWalkCodec.encode(full)
        val damaged = folder.newFile("1_x.walk")
        damaged.writeBytes(ByteArray(bytes.size))
        val sibling = folder.newFile("2_x.walk")
        sibling.writeBytes(WatchWalkCodec.encode(WatchRecordingFixtures.walk("x", points = 5)))
        val first = outbox.readForTransfer("x")!!.version
        assertThat(first.entryKey).isEqualTo(sibling.name)

        damaged.writeBytes(bytes)
        assertThat(outbox.waiting().single().entryKey).isEqualTo(damaged.name)
        assertThat(outbox.removeIfUnchanged("x", first)).isFalse()
        assertThat(sibling.exists()).isTrue()
        assertThat(damaged.readBytes()).isEqualTo(bytes)
    }

    @Test
    fun phoneUpdateReleasesBothLegacyAndCurrentMarkersBehindAnotherVersion() = runTest {
        for (id in listOf("x", "y", "z")) {
            val prefix = WatchWalkCodec.encode(WatchRecordingFixtures.walk(id, points = 5))
            folder.newFile("1_$id.walk").writeBytes(prefix)
            folder.newFile("2_$id.walk").writeBytes(WatchWalkCodec.encode(full.copy(id = id)))
            val key = if (id == "x") id else "1_$id.walk"
            val phoneVersion = if (id == "z") 8L else 7L
            folder.newFile("$key.rejected").writeText("${WatchWalkCodec.digest(prefix)}\n$phoneVersion\n1")
        }
        val sender = sender()
        sender.receive(
            WearableMessage("phone", WatchLinkPaths.WALK_REQUEST, WatchWalkTransferCodec.encodeWalkRequest(8L))
        )
        runCurrent()
        assertThat(stored).containsExactly("x", "y", "z").inOrder()
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + 1)
        assertThat(stored).containsExactly("x", "y", "z", "x", "y").inOrder()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("z")
        assertThat(outbox.waiting().map { it.entryKey }).containsExactly("1_z.walk")
    }

    @Test
    fun aStandingLegacyRefusalLetsTheBackgroundRetryStoreTheShorterSibling() = runTest {
        val bytes = WatchWalkCodec.encode(full)
        val digest = WatchWalkCodec.digest(bytes)
        val refused = folder.newFile("1_x.walk")
        refused.writeBytes(bytes)
        folder.newFile("x.rejected").writeText("$digest\n7\n1")
        folder.newFile("x.retries").writeText("$digest\n3")
        val prefix = WatchWalkCodec.encode(WatchRecordingFixtures.walk("x", points = 5))
        folder.newFile("2_x.walk").writeBytes(prefix)

        val sender = sender(refuse = digest)
        sender.retryInBackground()

        assertThat(offered).containsExactly(WatchWalkCodec.digest(prefix))
        assertThat(outbox.read("x")).isEqualTo(bytes)
        assertThat(outbox.retryCount("x")).isEqualTo(WatchWalkRetryCount(digest, 3))
        val version = sender.waiting.value.rejectedVersions.getValue("x")
        assertThat(version.entryKey).isEqualTo(refused.name)
        sender.discardRejected("x", version).join()
        assertThat(folder.root.list()!!.toList()).isEmpty()
    }

    @Test
    fun tryAgainProceedsPastAFreshRefusalWithoutWaitingForAnAutomaticRetry() = runTest {
        val paused = full.copy(
            points = full.points.mapIndexed { index, point ->
                if (index == 0) point else point.copy(flags = RecordingPointFlags.RESUMED)
            }
        )
        val bytes = WatchWalkCodec.encode(paused)
        assertThat(WatchWalkCodec.decode(bytes)?.isWorthKeeping).isFalse()
        val digest = WatchWalkCodec.digest(bytes)
        val refused = folder.newFile("1_x.walk")
        refused.writeBytes(bytes)
        outbox.markRejected("x", WatchWalkRejection(digest, 7L, 1L))
        val healthy = WatchWalkCodec.encode(WatchRecordingFixtures.walk("x", points = 5))
        folder.newFile("2_x.walk").writeBytes(healthy)

        val sender = sender(refuse = digest)
        sender.retryRejected()
        runCurrent()

        assertThat(offered).containsExactly(digest, WatchWalkCodec.digest(healthy)).inOrder()
        assertThat(outbox.read("x")).isEqualTo(bytes)
        assertThat(sender.waiting.value.rejectedVersions.getValue("x").entryKey).isEqualTo(refused.name)
    }

    @Test
    fun aFreshBackgroundRefusalLeavesTheNextAttemptToTheSiblingAfterRestart() = runTest {
        val bytes = WatchWalkCodec.encode(full)
        val digest = WatchWalkCodec.digest(bytes)
        val refused = folder.newFile("1_x.walk")
        refused.writeBytes(bytes)
        val healthy = WatchWalkCodec.encode(WatchRecordingFixtures.walk("x", points = 5))
        val sibling = folder.newFile("2_x.walk")
        sibling.writeBytes(healthy)

        assertThat(sender(refuse = digest).retryInBackground().triesAgain).isTrue()
        assertThat(outbox.retryCount("x", refused.name)).isEqualTo(WatchWalkRetryCount(digest, 1))
        assertThat(outbox.retryCount("x", sibling.name)).isNull()
        assertThat(outbox.read("x")).isEqualTo(bytes)
        assertThat(outbox.readForTransfer("x")?.bytes).isEqualTo(healthy)

        val restarted = sender(refuse = digest)
        assertThat(restarted.retryInBackground().triesAgain).isFalse()
        assertThat(offered).containsExactly(digest, WatchWalkCodec.digest(healthy)).inOrder()
        assertThat(outbox.retryCount("x", refused.name)).isEqualTo(WatchWalkRetryCount(digest, 1))
        assertThat(restarted.waiting.value.discardTarget).isEqualTo("x")
    }

    @Test
    fun aRepairOfARefusedSiblingChangesSelectionAndProtectsBothFilesFromAnOldReceipt() {
        val old = WatchWalkCodec.encode(full.copy(trailName = "Old"))
        val refused = folder.newFile("1_x.walk")
        refused.writeBytes(old)
        outbox.markRejected("x", WatchWalkRejection(WatchWalkCodec.digest(old), 7L, 1L))
        val sibling = folder.newFile("2_x.walk")
        sibling.writeBytes(WatchWalkCodec.encode(WatchRecordingFixtures.walk("x", points = 5)))
        val offered = outbox.readForTransfer("x")!!.version
        assertThat(offered.entryKey).isEqualTo(sibling.name)

        val repaired = WatchWalkCodec.encode(full)
        refused.writeBytes(repaired)
        assertThat(outbox.removeIfUnchanged("x", offered)).isFalse()
        assertThat(outbox.readForTransfer("x")?.bytes).isEqualTo(repaired)
        assertThat(sibling.exists()).isTrue()
    }
}
