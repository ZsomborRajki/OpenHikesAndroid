package app.openhikes.watch

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.watch.WatchTrailLinkFixture.Companion.WATCH
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchTrailCheckAskTest {
    private val fixture = WatchTrailLinkFixture()
    private val link = fixture.link
    private val hikes = fixture.hikes

    private fun TestScope.started(
        storage: LibraryStorage = LibraryStorage.Durable,
        library: HikeRepository = hikes,
        through: WearableMessageLink = link
    ): WatchTrailCheckAsk = WatchTrailCheckAsk(through, library, storage, backgroundScope).also {
        it.start()
        runCurrent()
    }

    private fun TestScope.settle() {
        advanceTimeBy(WatchTrailCheckAsk.CHANGES_SETTLE_MILLIS + 1L)
        runCurrent()
    }

    private fun asks() = link.sentTo(WatchLinkPaths.TRAIL_CHECK_REQUEST)

    private suspend fun reroute(hikeId: String) {
        val edited = fixture.editedLineFor(fixture.route.reversed())
        assertThat(hikes.applyRouteEdit(HikeId(hikeId), fixture.route, edited))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
    }

    @Test
    fun theProcessStartingAsksNothingAndTheAppFirstOnScreenAsksOnce() = runTest {
        val ask = started()
        settle()
        assertThat(link.sent).isEmpty()

        ask.onAppForegrounded()
        runCurrent()
        ask.onAppForegrounded()
        settle()

        assertThat(asks().single().nodeId).isEqualTo(WATCH)
        assertThat(WatchLinkCodec.isTrailCheckRequest(asks().single().payload)).isTrue()
    }

    /** Reversed, the line is as long as it was and has as many points. */
    @Test
    fun aRouteEditARenameAndADeletionEachAskOnce() = runTest {
        started()

        reroute("kept")
        settle()
        assertThat(asks()).hasSize(1)

        hikes.renameHike(HikeId("edited"), "Lake loop")
        settle()
        assertThat(asks()).hasSize(2)

        hikes.deleteHike(HikeId("edited"))
        settle()
        assertThat(asks()).hasSize(3)
    }

    @Test
    fun whatTheWatchDoesNotKeepAsksNothing() = runTest {
        started()
        val hike = checkNotNull(hikes.observeHike(HikeId("kept")).first())

        hikes.restoreHikeForTest(
            hike.copy(
                route = hike.route.map { it.copy(elevationMeters = 900.0) },
                trackDescription = "Steep at the end",
                commonsPhotosAsked = true
            )
        )
        hikes.setAutoFollowEnabled(HikeId("kept"), enabled = false)
        settle()

        assertThat(link.sent).isEmpty()
    }

    /** As from Drive sync, each hike a moment after the one before. */
    @Test
    fun manyHikesChangedOneAfterAnotherAskOnceAndHikesAddedNotAtAll() = runTest {
        started()
        val sample = checkNotNull(hikes.observeHike(HikeId("kept")).first())
        val arriving = (1..40).map { sample.copy(id = HikeId("synced-$it")) }

        arriving.forEach { arriveWithin(it) }
        settle()
        assertThat(asks()).isEmpty()

        arriving.forEach { arriveWithin(it.copy(title = "Renamed")) }
        settle()
        assertThat(asks()).hasSize(1)

        hikes.hikes.first().forEach { hikes.deleteHike(it.id) }
        settle()
        assertThat(asks()).hasSize(2)
    }

    private fun TestScope.arriveWithin(hike: Hike) {
        hikes.restoreHikeForTest(hike)
        advanceTimeBy(1_000L)
        runCurrent()
    }

    @Test
    fun aChangeTakenBackAtOnceAsksNothing() = runTest {
        started()

        hikes.renameHike(HikeId("kept"), "Rigde")
        runCurrent()
        hikes.renameHike(HikeId("kept"), "Ridge")
        settle()

        assertThat(asks()).isEmpty()
    }

    /** The watch may have answered the first ask with the name that was then taken back. */
    @Test
    fun aChangeTakenBackWhileTheAskGoesOutIsAskedAboutAgain() = runTest {
        val discovery = CompletableDeferred<Unit>()
        val slowLink = object : WearableMessageLink by link {
            override suspend fun nearbyPeers(capability: String): List<String> {
                discovery.await()
                return link.nearbyPeers(capability)
            }
        }
        started(through = slowLink)

        hikes.renameHike(HikeId("kept"), "Rigde")
        settle()
        hikes.renameHike(HikeId("kept"), "Ridge")
        runCurrent()
        discovery.complete(Unit)
        settle()

        assertThat(asks()).hasSize(2)
    }

    @Test
    fun anAskNoWatchTookIsMadeAgainWhenTheAppIsNextOpened() = runTest {
        val ask = started()
        ask.onAppForegrounded()
        runCurrent()
        link.clearSent()
        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, emptyList())
        hikes.deleteHike(HikeId("kept"))
        settle()
        assertThat(link.sent).isEmpty()

        link.setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
        ask.onAppForegrounded()
        runCurrent()

        assertThat(asks()).hasSize(1)
    }

    /** The stand-in lacks every hike the watch keeps, and none of them was deleted. */
    @Test
    fun aLaunchOnTemporaryStorageAsksNothing() = runTest {
        val ask = started(LibraryStorage { LibraryStorageState.TEMPORARY })

        ask.onAppForegrounded()
        hikes.renameHike(HikeId("edited"), "Lake loop")
        hikes.deleteHike(HikeId("kept"))
        settle()

        assertThat(link.sent).isEmpty()
    }

    /** Until the databases were tried, nobody knows whether what is missing was deleted. */
    @Test
    fun aLibraryStillBeingOpenedNeitherAsksNorCallsATrailGone() = runTest {
        val opening = CompletableDeferred<LibraryStorageState>()
        val storage = LibraryStorage { opening.await() }
        fixture.start(this, storage)
        val ask = started(storage)

        ask.onAppForegrounded()
        fixture.check(WatchTrailReceipt("not-in-the-stand-in", "r"))
        settle()
        assertThat(link.sent).isEmpty()

        opening.complete(LibraryStorageState.TEMPORARY)
        settle()
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun aLibraryThatReadsEmptyBeforeItsHikesAsksNothing() = runTest {
        val library = FakeHikeRepository()
        started(library = library)

        hikes.hikes.first().forEach { library.restoreHikeForTest(checkNotNull(hikes.observeHike(it.id).first())) }
        settle()

        assertThat(link.sent).isEmpty()
    }

    @Test
    fun theCheckThatAnswersADeletionHasTheTrailRemoved() = runTest {
        fixture.start(this)
        started()

        hikes.deleteHike(HikeId("kept"))
        settle()
        assertThat(asks()).hasSize(1)
        fixture.check(WatchTrailReceipt("kept", "r"))

        assertThat(fixture.sentGone()).containsExactly("kept")
    }
}
