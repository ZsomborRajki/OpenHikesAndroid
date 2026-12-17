package app.openhikes.wear.trail

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchTrailRepositoryTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
    }
    private val store = InMemoryWatchTrailStore()
    private val clock = TestClock()

    private fun TestScope.repository() =
        WatchTrailRepository(link = link, store = store, clock = clock, scope = backgroundScope)

    private fun trailMessage(sentAt: Long, from: String = PHONE, isRefresh: Boolean = false) = WearableMessage(
        from,
        WatchLinkPaths.TRAIL,
        checkNotNull(WatchLinkCodec.encodeTrail(watchTrail(sentAt = sentAt), isRefresh))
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

        repository.remove("hike-1")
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

    private companion object {
        const val PHONE = "phone-node"
    }
}
