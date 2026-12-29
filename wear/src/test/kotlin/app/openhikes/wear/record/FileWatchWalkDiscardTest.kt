package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkOutbox
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import app.openhikes.core.model.WatchWalkTransfer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileWatchWalkDiscardTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val outbox by lazy { FileWatchWalkOutbox(folder.root) }
    private val emptyDigest = WatchWalkCodec.digest(byteArrayOf())

    private fun TestScope.sender(queue: WatchWalkOutbox) = WatchWalkSender(
        FakeWearableMessageLink(),
        queue,
        FakeWatchWalkRetryScheduler(),
        { false },
        1L,
        StandardTestDispatcher(testScheduler),
        backgroundScope
    )

    @Test
    fun reloadSkipsLegacyMarkerChecksAfterAReplacementMarkerCouldNotBeWritten() = runTest {
        val file = folder.newFile("1_damaged.walk")
        RandomAccessFile(file, "rw").use { it.setLength(WatchWalkTransfer.MAX_WALK_BYTES + 1L) }
        folder.newFile("damaged.rejected").writeText("$emptyDigest\nlocal\n1")
        var lookups = 0
        val full = object : WatchWalkOutbox by outbox {
            override fun rejection(walkId: String, entryKey: String?): WatchWalkRejection? {
                lookups++
                return outbox.rejection(walkId, entryKey)
            }

            override fun markRejected(walkId: String, rejection: WatchWalkRejection, entryKey: String?): Nothing =
                throw IOException("Storage full")
        }
        val sender = sender(full)
        sender.reload()
        val first = sender.waiting.value.rejectedVersions.getValue("damaged")
        assertThat(first.digest).isNotEqualTo(emptyDigest)
        val initialLookups = lookups
        repeat(3) { sender.reload() }
        assertThat(lookups).isEqualTo(initialLookups)

        RandomAccessFile(file, "rw").use { it.write(1) }
        sender.discardRejected("damaged", first).join()
        assertThat(file.exists()).isTrue()
        val changed = sender.waiting.value.rejectedVersions.getValue("damaged")
        assertThat(changed).isNotEqualTo(first)
        sender.discardRejected("damaged", changed).join()
        assertThat(file.exists()).isFalse()
    }

    @Test
    fun onlyTheConfirmedFileAndItsOwnSidecarsGo() {
        folder.newFile("1_damaged.walk")
        val larger = folder.newFile("2_damaged.walk")
        RandomAccessFile(larger, "rw").use { it.setLength(WatchWalkTransfer.MAX_WALK_BYTES + 1L) }
        val version = checkNotNull(outbox.readForTransfer("damaged")).version
        val digest = version.digest
        outbox.markRejected("damaged", WatchWalkRejection(digest, null, 1L))
        outbox.markRetryCount("damaged", WatchWalkRetryCount(digest, 2))

        assertThat(outbox.removeIfUnchanged("damaged", version)).isTrue()
        val reopened = FileWatchWalkOutbox(folder.root)
        assertThat(reopened.waiting().single().walkId).isEqualTo("damaged")
        assertThat(reopened.readForTransfer("damaged")?.digest).isNotEqualTo(digest)
        assertThat(reopened.retryCount("damaged")).isNull()
        assertThat(reopened.rejection("damaged")).isNull()
        assertThat(reopened.removeIfUnchanged("damaged", version)).isFalse()
    }

    @Test
    fun anOfflineDiscardRevealsTheOtherVersionAndARepeatedCallbackCannotDeleteIt() = runTest {
        val larger = folder.newFile("2_damaged.walk")
        RandomAccessFile(larger, "rw").use { it.setLength(WatchWalkTransfer.MAX_WALK_BYTES + 1L) }
        folder.newFile("1_damaged.walk")
        val sender = sender(outbox)
        sender.reload()
        val first = sender.waiting.value.rejectedVersions.getValue("damaged")
        sender.discardRejected("damaged", first).join()
        sender.discardRejected("damaged", first).join()

        val waiting = sender.waiting.value
        assertThat(waiting.unsendableIds).containsExactly("damaged")
        val next = waiting.rejectedVersions.getValue("damaged")
        assertThat(next).isNotEqualTo(first)
        assertThat(waiting.startedAtById).containsEntry("damaged", if (next.digest == emptyDigest) 1L else 2L)
        assertThat(outbox.rejection("damaged")?.digest).isEqualTo(next.digest)
        sender.discardRejected("damaged", next).join()
        assertThat(sender.waiting.value.waitingIds).isEmpty()
    }

    @Test
    fun aSaveExtendingOneWalkAndItsReceiptLeaveTheOtherVersionAlone() {
        val full = WatchRecordingFixtures.walk(id = "damaged")
        val prefix = full.copy(points = full.points.take(5), endedAtEpochMillis = full.points[4].timestampEpochMillis)
        outbox.put(prefix)
        val saved = outbox.readForTransfer(full.id)!!.version
        val old = folder.newFile("1_damaged.walk")

        outbox.put(full)
        assertThat(outbox.read(full.id)).isEqualTo(WatchWalkCodec.encode(full))
        assertThat(outbox.removeIfUnchanged(full.id, saved)).isFalse()
        assertThat(outbox.removeIfUnchanged(full.id, outbox.readForTransfer(full.id)!!.version)).isTrue()
        assertThat(old.exists()).isTrue()
    }

    @Test
    fun competingDecodableVersionsStillSelectTheFullestWalk() {
        val earlier = WatchRecordingFixtures.walk(id = "walk", points = 5)
        val later = WatchRecordingFixtures.walk(id = "walk", startedAt = earlier.startedAtEpochMillis + 1_000L)
        outbox.put(earlier)
        val bytes = WatchWalkCodec.encode(later)
        folder.newFile("${later.startedAtEpochMillis}_walk.walk").writeBytes(bytes)

        assertThat(outbox.waiting().single().startedAtEpochMillis).isEqualTo(later.startedAtEpochMillis)
        assertThat(outbox.read("walk")).isEqualTo(bytes)
        assertThat(outbox.removeIfUnchanged("walk", outbox.readForTransfer("walk")!!.version)).isTrue()
        assertThat(outbox.read("walk")).isEqualTo(WatchWalkCodec.encode(earlier))
    }

    @Test
    fun interruptedReplacementListsTheSelectedWalkAndPreservesTheOtherVersionsRetryCount() {
        folder.newFile("1_damaged.walk")
        val damaged = outbox.readForTransfer("damaged")!!.version
        val walk = WatchRecordingFixtures.walk(id = "damaged")
        val bytes = WatchWalkCodec.encode(walk)
        folder.newFile("${walk.startedAtEpochMillis}_damaged.walk").writeBytes(bytes)
        val rejection = WatchWalkRejection(emptyDigest, null, 1L)
        outbox.markRejected("damaged", rejection)
        val count = WatchWalkRetryCount(emptyDigest, 2)
        outbox.markRetryCount("damaged", count)

        val selected = outbox.waiting().single()
        assertThat(selected.startedAtEpochMillis).isEqualTo(walk.startedAtEpochMillis)
        assertThat(selected.byteCount).isEqualTo(bytes.size.toLong())
        assertThat(outbox.removeIfUnchanged("damaged", damaged)).isFalse()
        assertThat(outbox.removeIfUnchanged("damaged", outbox.readForTransfer("damaged")!!.version)).isTrue()
        assertThat(outbox.read("damaged")).isEqualTo(byteArrayOf())
        assertThat(outbox.retryCount("damaged")).isEqualTo(count)
        assertThat(outbox.rejection("damaged")).isEqualTo(rejection)
    }
}
