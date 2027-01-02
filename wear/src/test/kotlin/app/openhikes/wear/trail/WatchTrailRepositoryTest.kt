package app.openhikes.wear.trail

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class WatchTrailRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
    }
    private val store = InMemoryWatchTrailStore()
    private val clock = TestClock()

    private fun TestScope.repository(trailStore: WatchTrailStore = store) =
        WatchTrailRepository(link = link, store = trailStore, clock = clock, scope = backgroundScope)

    private fun TestScope.fileStore(ops: WatchTrailFileOps = DefaultWatchTrailFileOps) = FileWatchTrailStore(
        directory = File(folder.root, FileWatchTrailStore.DIRECTORY),
        ioDispatcher = StandardTestDispatcher(testScheduler),
        fileOps = ops
    )

    private fun trailMessage(
        sentAt: Long,
        hikeId: String = "hike-1",
        title: String = "Ridge",
        from: String = PHONE,
        isRefresh: Boolean = false
    ) = WearableMessage(
        from,
        WatchLinkPaths.TRAIL,
        checkNotNull(WatchLinkCodec.encodeTrail(watchTrail(hikeId = hikeId, sentAt = sentAt, title = title), isRefresh))
    )

    @Test
    fun aTrailFromTheNearbyPhoneIsKeptAndAcknowledged() = runTest {
        val repository = repository()

        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()

        assertThat(repository.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-1")
        assertThat(store.stored.trails).hasSize(1)
        val receipt = WatchLinkCodec.decodeTrailReceipt(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED).single().payload)
        assertThat(receipt).isEqualTo(WatchTrailReceipt.of(watchTrail(sentAt = 1_000L)))
    }

    @Test
    fun aDoubledMessageIsAcknowledgedAgainAndAnOlderOneChangesNothing() = runTest {
        val repository = repository()
        repository.receive(trailMessage(sentAt = 2_000L))
        runCurrent()

        repository.receive(trailMessage(sentAt = 2_000L))
        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()

        assertThat(repository.shelf.value?.trails?.single()?.sentAtEpochMillis).isEqualTo(2_000L)
        assertThat(store.writes).isEqualTo(1)
        // The same line every time, so each copy is acknowledged: the watch holds what it says.
        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(3)
    }

    @Test
    fun theHikersSendIsAcknowledgedOverACopyStampedByAClockThatWasAhead() = runTest {
        val repository = repository()
        val now = clock.now().toEpochMilli()
        repository.receive(trailMessage(sentAt = now + 3_600_000L))
        runCurrent()
        link.clearSent()

        repository.receive(trailMessage(sentAt = now, title = "Ridge and back"))
        runCurrent()

        assertThat(store.stored.trails.single().title).isEqualTo("Ridge and back")
        val receipt = WatchLinkCodec.decodeTrailReceipt(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED).single().payload)
        assertThat(receipt).isEqualTo(WatchTrailReceipt.of(watchTrail(sentAt = now, title = "Ridge and back")))
    }

    @Test
    fun aNodeThatIsNotANearbyPhoneGetsNoAnswer() = runTest {
        val repository = repository()

        repository.receive(trailMessage(sentAt = 1_000L, from = "cloud-node"))
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).isEmpty()
    }

    @Test
    fun aBrokenMessageIsIgnored() = runTest {
        val repository = repository()

        repository.receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL, "{\"schemaVersion\":1".encodeToByteArray()))
        runCurrent()

        assertThat(store.writes).isEqualTo(0)
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun removingATrailTakesItOffTheShelfAndARefreshCannotBringItBack() = runTest {
        val repository = repository()
        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()

        assertThat(repository.remove("hike-1")).isTrue()
        repository.receive(trailMessage(sentAt = 1_000L, isRefresh = true))
        runCurrent()

        assertThat(repository.shelf.value?.trails).isEmpty()
        assertThat(store.stored.trails).isEmpty()
    }

    @Test
    fun aHikeThePhoneNoLongerHasIsRemoved() = runTest {
        val repository = repository()
        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()

        repository.receive(
            WearableMessage(PHONE, WatchLinkPaths.TRAIL_GONE, WatchLinkCodec.encodeTrailsGone(listOf("hike-1")))
        )
        runCurrent()

        assertThat(repository.shelf.value?.trails).isEmpty()
    }

    @Test
    fun checkingNamesTheKeptTrailsToTheNearbyPhoneOnly() = runTest {
        val repository = repository()
        repository.checkWithPhone()
        runCurrent()
        assertThat(link.sent).isEmpty()

        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()
        repository.checkWithPhone()
        runCurrent()

        val check = link.sentTo(WatchLinkPaths.TRAIL_CHECK).single()
        assertThat(check.nodeId).isEqualTo(PHONE)
        assertThat(WatchLinkCodec.decodeTrailCheck(check.payload))
            .containsExactly(WatchTrailReceipt.of(watchTrail(sentAt = 1_000L)))
    }

    @Test
    fun aFailedReplacementSendsNoReceiptKeepsOtherTrailsAndRetriesIdenticalRevision() = runTest {
        val ops = FaultyWatchTrailFileOps()
        val repository = repository(fileStore(ops))
        repository.receive(trailMessage(hikeId = "hike-1", sentAt = 1_000L))
        runCurrent()

        ops.failReplace = true
        val second = trailMessage(hikeId = "hike-2", sentAt = 2_000L)
        repository.receive(second)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(1)
        assertThat(repository.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-1")
        val afterRestart = repository(fileStore())
        afterRestart.load()
        runCurrent()
        assertThat(afterRestart.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-1")

        ops.failReplace = false
        repository.receive(second)
        runCurrent()

        val receipts = link.sentTo(WatchLinkPaths.TRAIL_RECEIVED).map { WatchLinkCodec.decodeTrailReceipt(it.payload) }
        assertThat(receipts).containsExactly(
            WatchTrailReceipt.of(watchTrail(hikeId = "hike-1", sentAt = 1_000L)),
            WatchTrailReceipt.of(watchTrail(hikeId = "hike-2", sentAt = 2_000L))
        ).inOrder()
        val reloaded = repository(fileStore())
        reloaded.load()
        runCurrent()
        assertThat(reloaded.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-2", "hike-1").inOrder()
    }

    @Test
    fun aFailedWriteOnANewerRevisionRetriesInsteadOfAcknowledgingTheOldCopy() = runTest {
        val ops = FaultyWatchTrailFileOps()
        val repository = repository(fileStore(ops))
        repository.receive(trailMessage(hikeId = "hike-1", sentAt = 1_000L, title = "Old"))
        runCurrent()

        ops.failWrite = true
        val updated = trailMessage(hikeId = "hike-1", sentAt = 2_000L, title = "New")
        repository.receive(updated)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(1)
        assertThat(repository.shelf.value?.trail("hike-1")?.title).isEqualTo("Old")

        ops.failWrite = false
        repository.receive(updated)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(2)
        val reloaded = repository(fileStore())
        reloaded.load()
        runCurrent()
        assertThat(reloaded.shelf.value?.trail("hike-1")?.title).isEqualTo("New")
    }

    @Test
    fun aFailedRemovalIsNotReportedAsFinalAndSuccessfulRetryKeepsTheRemovalMarker() = runTest {
        val ops = FaultyWatchTrailFileOps()
        val repository = repository(fileStore(ops))
        repository.receive(trailMessage(hikeId = "hike-1", sentAt = 1_000L))
        runCurrent()

        ops.failWrite = true
        assertThat(repository.remove("hike-1")).isFalse()
        assertThat(repository.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-1")
        repository.receive(
            WearableMessage(PHONE, WatchLinkPaths.TRAIL_GONE, WatchLinkCodec.encodeTrailsGone(listOf("hike-1")))
        )
        runCurrent()
        assertThat(repository.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-1")

        val stillThere = repository(fileStore())
        stillThere.load()
        runCurrent()
        assertThat(stillThere.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-1")

        ops.failWrite = false
        assertThat(repository.remove("hike-1")).isTrue()
        assertThat(repository.shelf.value?.trails).isEmpty()

        val restarted = repository(fileStore())
        restarted.load()
        runCurrent()
        restarted.receive(trailMessage(hikeId = "hike-1", sentAt = 1_000L, isRefresh = true))
        restarted.receive(trailMessage(hikeId = "hike-1", sentAt = 1_000L, isRefresh = false))
        runCurrent()
        assertThat(restarted.shelf.value?.trails).isEmpty()
        assertThat(restarted.shelf.value?.removed?.map { it.hikeId }).containsExactly("hike-1")
    }

    @Test
    fun aTemporaryReadFailureDoesNotOverwriteOtherTrailsOnDisk() = runTest {
        val initial = repository(fileStore())
        initial.receive(trailMessage(hikeId = "hike-1", sentAt = 1_000L))
        runCurrent()

        val ops = FaultyWatchTrailFileOps().apply { failRead = true }
        val restarted = repository(fileStore(ops))
        val second = trailMessage(hikeId = "hike-2", sentAt = 2_000L)
        restarted.receive(second)
        runCurrent()

        assertThat(restarted.shelf.value).isNull()
        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(1)

        ops.failRead = false
        restarted.receive(second)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(2)
        val verified = repository(fileStore())
        verified.load()
        runCurrent()
        assertThat(verified.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-2", "hike-1").inOrder()
    }

    @Test
    fun activeFollowProtectionSurvivesAFailedWriteAndRetryAtCapacity() = runTest {
        val ops = FaultyWatchTrailFileOps()
        val repository = repository(fileStore(ops))
        for (index in 0 until WatchTrailShelf.CAPACITY) {
            repository.receive(trailMessage(hikeId = "hike-$index", sentAt = (index + 1) * 1_000L))
        }
        runCurrent()
        assertThat(repository.startFollowing("hike-0")).isNotNull()

        ops.failReplace = true
        val overflow = trailMessage(hikeId = "hike-overflow", sentAt = 20_000L)
        repository.receive(overflow)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(WatchTrailShelf.CAPACITY)
        assertThat(repository.shelf.value?.trail("hike-overflow")).isNull()
        assertThat(repository.shelf.value?.trail("hike-1")).isNotNull()

        ops.failReplace = false
        repository.receive(overflow)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(WatchTrailShelf.CAPACITY + 1)
        val reloaded = repository(fileStore())
        reloaded.load()
        runCurrent()
        val keptIds = reloaded.shelf.value?.trails?.map { it.hikeId }
        assertThat(keptIds).hasSize(WatchTrailShelf.CAPACITY)
        assertThat(keptIds).contains("hike-0")
        assertThat(keptIds).contains("hike-overflow")
        assertThat(keptIds).doesNotContain("hike-1")
    }

    @Test
    fun afterAFailedReplacementARestartedWatchKeepsTheResentRevisionAndOtherTrails() = runTest {
        val ops = FaultyWatchTrailFileOps()
        val repository = repository(fileStore(ops))
        repository.receive(trailMessage(hikeId = "hike-1", sentAt = 1_000L))
        runCurrent()
        ops.failReplace = true
        val second = trailMessage(hikeId = "hike-2", sentAt = 2_000L)
        repository.receive(second)
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(1)

        val restarted = repository(fileStore())
        restarted.receive(second)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED).map { WatchLinkCodec.decodeTrailReceipt(it.payload) })
            .containsExactly(
                WatchTrailReceipt.of(watchTrail(hikeId = "hike-1", sentAt = 1_000L)),
                WatchTrailReceipt.of(watchTrail(hikeId = "hike-2", sentAt = 2_000L))
            ).inOrder()
        val reloaded = repository(fileStore())
        reloaded.load()
        runCurrent()
        assertThat(reloaded.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-2", "hike-1").inOrder()
    }

    @Test
    fun aFailedSyncAfterTheReplacementSendsNoReceiptAndTheResendWritesAgain() = runTest {
        val ops = FaultyWatchTrailFileOps()
        val repository = repository(fileStore(ops))
        repository.receive(trailMessage(hikeId = "hike-1", sentAt = 1_000L))
        runCurrent()

        ops.failSync = true
        val second = trailMessage(hikeId = "hike-2", sentAt = 2_000L)
        repository.receive(second)
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(1)
        assertThat(repository.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-1")
        assertThat(repository.remove("hike-1")).isFalse()

        ops.failSync = false
        repository.receive(second)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(2)
        assertThat(repository.shelf.value?.trails?.map { it.hikeId }).containsExactly("hike-2", "hike-1").inOrder()
    }

    @Test
    fun aRemovalWhoseCallerIsCancelledMidWriteStillPublishesSoTheOldCopyIsNotAcknowledged() = runTest {
        val repository = repository()
        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()

        val written = CompletableDeferred<Unit>()
        store.afterWrite = written
        val removal = launch { repository.remove("hike-1") }
        runCurrent()
        removal.cancel()
        written.complete(Unit)
        runCurrent()

        assertThat(repository.shelf.value?.trails).isEmpty()
        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(1)
        assertThat(store.stored.trails).isEmpty()
    }

    @Test
    fun aFollowCannotStartOnTheTrailAFullShelfIsDroppingWhileItWrites() = runTest {
        val repository = repository()
        for (index in 0 until WatchTrailShelf.CAPACITY) {
            repository.receive(trailMessage(hikeId = "hike-$index", sentAt = (index + 1) * 1_000L))
        }
        runCurrent()

        val written = CompletableDeferred<Unit>()
        store.afterWrite = written
        repository.receive(trailMessage(hikeId = "hike-overflow", sentAt = 20_000L))
        runCurrent()

        assertThat(repository.shelf.value?.trail("hike-0")).isNotNull()
        assertThat(repository.startFollowing("hike-0")).isNull()
        assertThat(repository.followingHikeId).isNull()
        assertThat(repository.startFollowing("hike-1")).isNotNull()

        written.complete(Unit)
        runCurrent()
        assertThat(repository.shelf.value?.trail("hike-0")).isNull()
        assertThat(repository.shelf.value?.trail("hike-1")).isNotNull()
        assertThat(repository.followingHikeId).isEqualTo("hike-1")
    }

    @Test
    fun aPhoneThatLeavesDuringTheWriteGetsNoReceipt() = runTest {
        val repository = repository()
        val written = CompletableDeferred<Unit>()
        store.afterWrite = written
        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()

        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, emptyList())
        written.complete(Unit)
        runCurrent()

        assertThat(repository.shelf.value?.trail("hike-1")).isNotNull()
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun aRemovalDuringThePeerLookupIsNotAnsweredWithAReceiptForTheRemovedCopy() = runTest {
        val pausing = PausingPeersLink(link)
        val repository = WatchTrailRepository(link = pausing, store = store, clock = clock, scope = backgroundScope)
        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()

        val lookup = CompletableDeferred<Unit>()
        pausing.lookup = lookup
        repository.receive(trailMessage(sentAt = 1_000L))
        runCurrent()
        assertThat(repository.remove("hike-1")).isTrue()
        lookup.complete(Unit)
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.TRAIL_RECEIVED)).hasSize(1)
        assertThat(repository.shelf.value?.trails).isEmpty()
    }

    /** Holds every nearby-peer lookup until [lookup] completes. */
    private class PausingPeersLink(private val delegate: FakeWearableMessageLink) : WearableMessageLink by delegate {
        var lookup: CompletableDeferred<Unit>? = null

        override suspend fun nearbyPeers(capability: String): List<String> {
            lookup?.await()
            return delegate.nearbyPeers(capability)
        }
    }

    private companion object {
        const val PHONE = "phone-node"
    }
}
