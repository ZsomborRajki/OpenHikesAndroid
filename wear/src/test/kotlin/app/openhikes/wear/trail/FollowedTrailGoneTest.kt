package app.openhikes.wear.trail

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The hiker is out on a trail: it must not vanish because its hike was deleted on the phone. */
@OptIn(ExperimentalCoroutinesApi::class)
class FollowedTrailGoneTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
    }
    private val store = InMemoryWatchTrailStore(
        listOf("hike-1", "hike-2").fold(WatchTrailShelf()) { shelf, hikeId ->
            shelf.accept(watchTrail(hikeId = hikeId), nowEpochMillis = 1L).first
        }
    )

    private fun TestScope.following(hikeId: String): WatchTrailRepository {
        val repository = WatchTrailRepository(link, store, TestClock(), backgroundScope)
        repository.load()
        runCurrent()
        assertThat(repository.startFollowing(hikeId)).isNotNull()
        return repository
    }

    private fun TestScope.goneOnThePhone(repository: WatchTrailRepository, vararg hikeIds: String) {
        val gone = WatchLinkCodec.encodeTrailsGone(hikeIds.toList())
        repository.receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL_GONE, gone))
        runCurrent()
    }

    private fun kept(): List<WatchTrail> = store.stored.trails

    @Test
    fun theFollowedTrailStaysUntilTheFollowStopsAndTheOthersGoAtOnce() = runTest {
        val repository = following("hike-1")

        goneOnThePhone(repository, "hike-1", "hike-2")
        assertThat(kept().map { it.hikeId }).containsExactly("hike-1")
        assertThat(repository.followingHikeId).isEqualTo("hike-1")

        repository.stopFollowing()
        runCurrent()
        assertThat(kept()).isEmpty()
    }

    @Test
    fun aFollowStartedAnewKeepsTheTrailUntilItStopsToo() = runTest {
        val repository = following("hike-1")
        goneOnThePhone(repository, "hike-1")

        repository.stopFollowing()
        assertThat(repository.startFollowing("hike-1")).isNotNull()
        runCurrent()
        assertThat(kept().map { it.hikeId }).contains("hike-1")

        repository.stopFollowing()
        runCurrent()
        assertThat(kept().map { it.hikeId }).containsExactly("hike-2")
    }

    @Test
    fun aTrailThePhoneSentAgainAfterItsDeletionStays() = runTest {
        val repository = following("hike-1")
        goneOnThePhone(repository, "hike-1")
        val again = watchTrail(sentAt = 2_000L)
        val payload = checkNotNull(WatchLinkCodec.encodeTrail(again))
        repository.receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL, payload))
        runCurrent()

        repository.stopFollowing()
        runCurrent()

        assertThat(kept()).contains(again)
    }

    private companion object {
        const val PHONE = "phone"
    }
}
