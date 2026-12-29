package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.WatchWalkFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkSenderDiscardTest {
    private val outbox = InMemoryWatchWalkOutbox()
    private val offers = mutableListOf<String>()
    private val link = object : WearableMessageLink {
        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> =
            if (capability == WatchLinkPaths.PHONE_CAPABILITY) listOf(PHONE) else emptyList()

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            if (path == WatchLinkPaths.WALK_OFFER) {
                WatchWalkTransferCodec.decodeOffer(payload)?.let { offers += it.walkId }
            }
            return true
        }
    }

    private fun TestScope.started(
        outbox: WatchWalkOutbox = this@WatchWalkSenderDiscardTest.outbox,
        ioDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)
    ): WatchWalkSender = WatchWalkSender(
        link = link,
        outbox = outbox,
        retryScheduler = FakeWatchWalkRetryScheduler { currentTime },
        recordingCheck = WatchWalkRecordingCheck { false },
        appVersion = WATCH_VERSION,
        ioDispatcher = ioDispatcher,
        scope = backgroundScope
    ).also {
        it.hold(WatchQueueHold.None)
    }

    @Test
    fun discardRejectedRechecksTheOutboxBeforeDeleting() = runTest {
        val walk = WatchWalkFixtures.walk(id = "walk-1")
        outbox.put(walk)
        val digest = WatchWalkCodec.digest(WatchWalkCodec.encode(walk))
        outbox.markRejected(walk.id, WatchWalkRejection(digest, phoneVersion = 7L, watchVersion = WATCH_VERSION))
        val sender = started()
        sender.reload()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")

        // The rejection was cleared on disk without the cached state seeing it yet.
        outbox.clearRejections { it.digest == digest }
        sender.discardRejected("walk-1", sender.waiting.value.rejectedVersions.getValue("walk-1"))
        runCurrent()

        assertThat(outbox.walkIds).containsExactly("walk-1")
        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun aFailedDiscardKeepsTheWalkRejectedAndVisiblyRetryableWithoutAutoSending() = runTest {
        val walk = WatchWalkFixtures.walk(id = "walk-1")
        outbox.put(walk)
        val digest = WatchWalkCodec.digest(WatchWalkCodec.encode(walk))
        outbox.markRejected(walk.id, WatchWalkRejection(digest, phoneVersion = 7L, watchVersion = WATCH_VERSION))
        val sender = started()
        sender.reload()
        assertThat(sender.waiting.value.startedAtById).containsEntry("walk-1", walk.startedAtEpochMillis)

        outbox.failRemovals = true
        sender.discardRejected("walk-1", sender.waiting.value.rejectedVersions.getValue("walk-1"))
        runCurrent()

        assertThat(outbox.walkIds).containsExactly("walk-1")
        assertThat(outbox.rejection("walk-1")).isNotNull()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")
        assertThat(sender.waiting.value.discardFailed).isTrue()

        // The failed discard must not drop the rejection marker and return it to automatic sending.
        sender.send()
        advanceTimeBy(3_600_000L)
        assertThat(offers).isEmpty()

        sender.acknowledgeDiscardFailed()
        assertThat(sender.waiting.value.discardFailed).isFalse()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")

        // Dismissing the note keeps the failed walk as the one Discard offers again, and a reload
        // neither brings the note back nor forgets that walk.
        sender.reload()
        assertThat(sender.waiting.value.discardFailed).isFalse()
        assertThat(sender.waiting.value.discardFailedWalkId).isEqualTo("walk-1")

        outbox.failRemovals = false
        sender.discardRejected("walk-1", sender.waiting.value.rejectedVersions.getValue("walk-1"))
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
        assertThat(sender.waiting.value.rejectedIds).isEmpty()
        assertThat(sender.waiting.value.discardFailed).isFalse()
        assertThat(sender.waiting.value.discardFailedWalkId).isNull()
    }

    @Test
    fun aPhoneRequestCannotLetARejectionGoBetweenDiscardsCheckAndItsRemoval() = runTest {
        val walk = WatchWalkFixtures.walk(id = "walk-1")
        outbox.put(walk)
        val digest = WatchWalkCodec.digest(WatchWalkCodec.encode(walk))
        outbox.markRejected(walk.id, WatchWalkRejection(digest, phoneVersion = 7L, watchVersion = WATCH_VERSION))
        val events = mutableListOf<String>()
        var onCheck: (() -> Unit)? = null
        val gated = object : WatchWalkOutbox by outbox {
            override fun rejection(walkId: String, entryKey: String?): WatchWalkRejection? {
                onCheck?.also { onCheck = null }?.invoke()
                return outbox.rejection(walkId)
            }

            override fun removeIfUnchanged(
                walkId: String,
                version: WatchWalkVersion,
                refusals: WatchWalkRefusals
            ): Boolean {
                events += "remove:$walkId"
                return outbox.removeIfUnchanged(walkId, version, refusals)
            }

            override fun clearRejections(which: (WatchWalkRejection) -> Boolean) {
                events += "clear"
                outbox.clearRejections(which)
            }
        }
        // Disk work is dispatched, so the request can run between the discard's check and removal.
        val sender = started(gated, StandardTestDispatcher(testScheduler))
        sender.reload()

        // A newer phone asks for walks just as the discard reads the rejection for its check.
        onCheck = {
            sender.receive(
                WearableMessage(PHONE, WatchLinkPaths.WALK_REQUEST, WatchWalkTransferCodec.encodeWalkRequest(8L))
            )
        }
        sender.discardRejected("walk-1", sender.waiting.value.rejectedVersions.getValue("walk-1"))
        runCurrent()

        // The discard, confirmed while the rejection stood, ends before the request lets it go.
        assertThat(events).containsExactly("remove:walk-1", "clear").inOrder()
        assertThat(outbox.walkIds).isEmpty()
        assertThat(offers).isEmpty()
    }

    private companion object {
        const val PHONE = "phone-1"
        const val WATCH_VERSION = 3L
    }
}
