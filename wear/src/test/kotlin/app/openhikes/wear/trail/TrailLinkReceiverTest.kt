package app.openhikes.wear.trail

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchMapPicture
import app.openhikes.core.common.watch.WatchTrailMapCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrailLinkReceiverTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
    }
    private val pictures = InMemoryWatchMapPictureStore()
    private val trailStore = InMemoryWatchTrailStore()
    private var isRecording = false

    private fun TestScope.receiver(): TrailLinkReceiver {
        val trails = WatchTrailRepository(link, trailStore, TestClock(), backgroundScope)
        val maps = WatchTrailMapRepository(link, pictures, trails, { isRecording }, backgroundScope)
        return TrailLinkReceiver(trails, maps, backgroundScope)
    }

    private fun trailMessage(isRefresh: Boolean = false) = WearableMessage(
        PHONE,
        WatchLinkPaths.TRAIL,
        checkNotNull(WatchLinkCodec.encodeTrail(watchTrail(), isRefresh))
    )

    private fun requested(): List<String?> = link.sentTo(WatchLinkPaths.TRAIL_MAP_REQUEST).map {
        WatchTrailMapCodec.decodeRequest(it.payload)?.hikeId
    }

    @Test
    fun aTrailSentToTheWatchIsKeptAndThenItsMapIsAskedForEvenDuringARecording() = runTest {
        isRecording = true

        receiver().receive(trailMessage())
        runCurrent()

        assertThat(trailStore.stored.trail("hike-1")).isNotNull()
        assertThat(requested()).containsExactly("hike-1")
    }

    @Test
    fun aNewerCopyThePhoneSentByItselfWaitsForTheEndOfARecording() = runTest {
        trailStore.stored = WatchTrailShelf().accept(watchTrail(), nowEpochMillis = 1L).first
        isRecording = true
        val receiver = receiver()

        receiver.receive(trailMessage(isRefresh = true))
        runCurrent()
        assertThat(requested()).isEmpty()

        isRecording = false
        receiver.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        runCurrent()
        assertThat(requested()).containsExactly("hike-1")
    }

    @Test
    fun aPictureThatArrivesIsKept() = runTest {
        trailStore.stored = WatchTrailShelf().accept(watchTrail(), nowEpochMillis = 1L).first
        val square = WatchTrailMap(watchTrail()).squares.last()
        val picture = checkNotNull(WatchTrailMapCodec.encodePicture(WatchMapPicture(square, byteArrayOf(7))))

        receiver().receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL_MAP_PICTURE, picture))
        runCurrent()

        assertThat(pictures.pictures.keys).containsExactly(square)
    }

    @Test
    fun aRemovalThatStartsTheAppTakesThePicturesToo() = runTest {
        trailStore.stored = WatchTrailShelf().accept(watchTrail(), nowEpochMillis = 1L).first
        pictures.pictures[WatchTrailMap(watchTrail()).squares.first()] = byteArrayOf(7)
        val gone = WatchLinkCodec.encodeTrailsGone(listOf("hike-1"))

        receiver().receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL_GONE, gone))
        runCurrent()

        assertThat(trailStore.stored.trails).isEmpty()
        assertThat(pictures.pictures).isEmpty()
        assertThat(requested()).isEmpty()
    }

    @Test
    fun thePhonesAskLeadsToOneCheckThatNamesTheKeptTrailsAndNothingElse() = runTest {
        trailStore.stored = WatchTrailShelf().accept(watchTrail(), nowEpochMillis = 1L).first
        val ask = WatchLinkCodec.encodeTrailCheckRequest()

        receiver().receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL_CHECK_REQUEST, ask))
        runCurrent()

        val check = link.sent.single()
        assertThat(check.path).isEqualTo(WatchLinkPaths.TRAIL_CHECK)
        assertThat(WatchLinkCodec.decodeTrailCheck(check.payload)).containsExactly(WatchTrailReceipt.of(watchTrail()))
    }

    @Test
    fun aWatchThatKeepsNoTrailAnswersThePhonesAskWithNothing() = runTest {
        val ask = WatchLinkCodec.encodeTrailCheckRequest()

        receiver().receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL_CHECK_REQUEST, ask))
        runCurrent()

        assertThat(link.sent).isEmpty()
    }

    private companion object {
        const val PHONE = "phone"
    }
}
