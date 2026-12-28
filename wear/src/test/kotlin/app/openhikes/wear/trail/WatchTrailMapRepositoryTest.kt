package app.openhikes.wear.trail

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchMapPicture
import app.openhikes.core.common.watch.WatchMapRequest
import app.openhikes.core.common.watch.WatchTrailMapCodec
import app.openhikes.core.common.watch.WatchWalkRecordingCheck
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchMapBlock
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchTrailMapRepositoryTest {
    private val phone = PhoneDouble()
    private val store = InMemoryWatchMapPictureStore()
    private val trailStore = InMemoryWatchTrailStore(WatchTrailShelf().with(watchTrail()))
    private val squares = WatchTrailMap(watchTrail()).squares
    private var isRecording = false

    /** Whether the phone has answered the last ask whether it records. */
    private val hasAnswered = MutableStateFlow(true)
    private lateinit var trails: WatchTrailRepository
    private lateinit var maps: WatchTrailMapRepository

    /** The phone in reach: answers each request at once with [draws]'s picture of each square. */
    private inner class PhoneDouble(val link: FakeWearableMessageLink = FakeWearableMessageLink()) :
        WearableMessageLink by link {
        var isAnswering = true
        var draws: (TileAddress) -> ByteArray? = { byteArrayOf(it.x.toByte()) }
        val requests = mutableListOf<WatchMapRequest>()

        init {
            link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
        }

        /** Hears of each request before it is answered. */
        var onRequest: () -> Unit = {}

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            val request = WatchTrailMapCodec.decodeRequest(payload).takeIf { path == WatchLinkPaths.TRAIL_MAP_REQUEST }
                ?: return link.send(nodeId, path, payload)
            requests += request
            onRequest()
            if (isAnswering) request.block.squares.forEach { maps.receive(picture(it, draws(it))) }
            return true
        }
    }

    private fun picture(square: TileAddress, image: ByteArray?, from: String = PHONE) = WearableMessage(
        from,
        WatchLinkPaths.TRAIL_MAP_PICTURE,
        checkNotNull(WatchTrailMapCodec.encodePicture(WatchMapPicture(square, image)))
    )

    private fun TestScope.start() {
        trails = WatchTrailRepository(phone, trailStore, TestClock(), backgroundScope)
        val recordingCheck = object : WatchWalkRecordingCheck {
            override suspend fun refreshIfUnknown() {
                hasAnswered.first { it }
            }

            override fun mayBeRecording(): Boolean = isRecording || !hasAnswered.value
        }
        maps = WatchTrailMapRepository(phone, store, trails, recordingCheck, backgroundScope)
    }

    private fun TestScope.fetch(asked: Boolean = true) {
        maps.fetch(asked)
        runCurrent()
    }

    @Test
    fun everyPictureATrailLacksIsAskedForBlockByBlockAndKept() = runTest {
        store.pictures[squares.first()] = byteArrayOf(42)
        start()

        fetch()

        assertThat(phone.requests.flatMap { it.block.squares }).containsExactlyElementsIn(squares.drop(1))
        assertThat(phone.requests.map { it.block }).isEqualTo(WatchMapBlock.of(squares.drop(1)))
        assertThat(phone.requests.map { it.hikeId }.distinct()).containsExactly("hike-1")
        assertThat(store.pictures.keys).containsExactlyElementsIn(squares)
        assertThat(maps.held.value).containsExactlyElementsIn(squares)

        phone.requests.clear()
        fetch()
        assertThat(phone.requests).isEmpty()
    }

    @Test
    fun aPhoneThatStopsAnsweringEndsTheRoundAndTheNextOneStartsWithWhatIsMissing() = runTest {
        start()
        phone.isAnswering = false
        fetch()
        assertThat(phone.requests).hasSize(1)

        advanceTimeBy(WatchTrailMapRepository.ANSWER_TIMEOUT_MILLIS + 1)
        runCurrent()
        assertThat(phone.requests).hasSize(1)

        phone.isAnswering = true
        fetch()
        assertThat(store.pictures.keys).containsExactlyElementsIn(squares)
    }

    /** Each picture that arrives gives the next as long again: a slow phone is not a silent one. */
    @Test
    fun aSlowPhoneIsWaitedForAsLongAsItKeepsAnswering() = runTest {
        start()
        phone.isAnswering = false
        fetch()
        val block = phone.requests.single().block.squares

        for (square in block) {
            advanceTimeBy(WatchTrailMapRepository.ANSWER_TIMEOUT_MILLIS - 1_000)
            maps.receive(picture(square, byteArrayOf(1)))
            runCurrent()
        }

        assertThat(store.pictures.keys).containsAtLeastElementsIn(block)
        assertThat(phone.requests).hasSize(2)
    }

    /**
     * Android closed the app while the phone was drawing: the picture starts it again, is kept, and has
     * the rest asked for, with nobody opening the app.
     */
    @Test
    fun aPictureThatStartsTheAppIsKeptAndTheRestIsAskedFor() = runTest {
        start()

        maps.receive(picture(squares.first(), byteArrayOf(9)))
        runCurrent()

        assertThat(store.pictures[squares.first()]).isEqualTo(byteArrayOf(9))
        assertThat(phone.requests.flatMap { it.block.squares }).containsExactlyElementsIn(squares.drop(1))
        assertThat(store.pictures.keys).containsExactlyElementsIn(squares)
    }

    @Test
    fun aPhoneThatCanDrawNothingIsNotAskedForTheWholeTrail() = runTest {
        phone.draws = { null }
        start()

        fetch()

        assertThat(WatchMapBlock.of(squares).size).isGreaterThan(WatchTrailMapRepository.MAX_BLOCKS_REFUSED)
        assertThat(phone.requests).hasSize(WatchTrailMapRepository.MAX_BLOCKS_REFUSED)
        assertThat(store.pictures).isEmpty()
    }

    /** The first trail lies outside every download, the second inside one: it is not held up for ever. */
    @Test
    fun aTrailThePhoneCannotDrawDoesNotHoldUpTheNext() = runTest {
        val covered = trailElsewhere()
        val drawable = WatchTrailMap(covered).squares.toSet()
        trailStore.stored = WatchTrailShelf().with(covered).with(watchTrail())
        phone.draws = { square -> byteArrayOf(1).takeIf { square in drawable } }
        start()

        fetch()

        assertThat(trails.shelf.value?.trails?.first()?.hikeId).isEqualTo("hike-1")
        assertThat(phone.requests.count { it.hikeId == "hike-1" })
            .isEqualTo(WatchTrailMapRepository.MAX_BLOCKS_REFUSED)
        assertThat(store.pictures.keys).containsExactlyElementsIn(drawable)
    }

    /** Out of reach it may still be connected through Google's servers, where nothing of a hike goes. */
    @Test
    fun aPhoneThatGoesOutOfReachIsSentNothingMore() = runTest {
        start()
        phone.onRequest = { phone.link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, emptyList()) }

        fetch()

        assertThat(WatchMapBlock.of(squares).size).isGreaterThan(1)
        assertThat(phone.requests).hasSize(1)
    }

    /** Android closed the app; the removal that starts it again takes the pictures with it. */
    @Test
    fun followingTheShelfAloneLetsGoOfPicturesAndAsksForNothing() = runTest {
        trailStore.stored = WatchTrailShelf()
        store.pictures[squares.first()] = byteArrayOf(1)
        start()

        maps.followShelf()
        trails.load()
        runCurrent()

        assertThat(store.pictures).isEmpty()
        assertThat(phone.requests).isEmpty()
    }

    /** The phone coming back in reach is nobody's ask: it waits for the end of the recording. */
    @Test
    fun nothingUnaskedIsSentWhileAHikeIsRecorded() = runTest {
        isRecording = true
        start()

        fetch(asked = false)
        assertThat(phone.requests).isEmpty()

        fetch(asked = true)
        assertThat(store.pictures.keys).containsExactlyElementsIn(squares)
    }

    /** The open app asks each minute whether the phone records: an unasked round waits, then goes on. */
    @Test
    fun anUnaskedRoundWaitsForThePhonesAnswerBeforeItsNextBlock() = runTest {
        start()
        phone.onRequest = {
            phone.onRequest = {}
            hasAnswered.value = false
        }

        fetch(asked = false)
        assertThat(phone.requests).hasSize(1)

        hasAnswered.value = true
        runCurrent()
        assertThat(phone.requests.map { it.block }).isEqualTo(WatchMapBlock.of(squares))
        assertThat(store.pictures.keys).containsExactlyElementsIn(squares)
    }

    @Test
    fun anUnaskedRoundEndsWhenThePhoneAnswersThatItRecords() = runTest {
        start()
        phone.onRequest = { hasAnswered.value = false }
        fetch(asked = false)
        assertThat(phone.requests).hasSize(1)

        isRecording = true
        hasAnswered.value = true
        runCurrent()

        assertThat(phone.requests).hasSize(1)
    }

    @Test
    fun aRefreshElsewhereLeavesTheFollowedMapReadableOfflineUntilStop() = runTest {
        val edited = refreshWhileFollowing(longitude = 9.0)
        assertThat(edited.intersect(squares)).isEmpty()
        phone.link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, emptyList())

        squares.forEach { assertThat(maps.read(it)).isEqualTo(byteArrayOf(it.x.toByte())) }
        assertThat(maps.held.value).containsExactlyElementsIn(squares + edited)

        trails.stopFollowing()
        runCurrent()
        assertThat(store.pictures.keys).containsExactlyElementsIn(edited)
        assertThat(maps.held.value).containsExactlyElementsIn(edited)
    }

    @Test
    fun anOverlappingRefreshReusesSharedSquaresAndStopDropsOnlyTheOldOnes() = runTest {
        val edited = refreshWhileFollowing(longitude = 8.006)
        assertThat(edited.intersect(squares)).isNotEmpty()
        assertThat(squares - edited).isNotEmpty()
        assertThat(phone.requests.flatMap { it.block.squares }).containsExactlyElementsIn(edited - squares.toSet())
        assertThat(store.pictures.keys).containsExactlyElementsIn(edited + squares)

        trails.stopFollowing()
        runCurrent()
        assertThat(store.pictures.keys).containsExactlyElementsIn(edited)
        assertThat(maps.held.value).containsExactlyElementsIn(edited)
    }

    private fun TestScope.refreshWhileFollowing(longitude: Double): Set<TileAddress> {
        start()
        fetch()
        val original = watchTrail()
        assertThat(trails.startFollowing(original.hikeId)).isEqualTo(original)
        phone.requests.clear()
        val edited = original.copy(
            points = original.points.map { it.copy(longitude = longitude) },
            sentAtEpochMillis = original.sentAtEpochMillis + 1
        )
        val payload = checkNotNull(WatchLinkCodec.encodeTrail(edited, isRefresh = true))
        TrailLinkReceiver(trails, maps, backgroundScope).receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL, payload))
        runCurrent()
        assertThat(trails.shelf.value?.trail(original.hikeId)).isEqualTo(edited)
        assertThat(trails.followingHikeId).isEqualTo(original.hikeId)
        return WatchTrailMap(edited).squares.toSet()
    }

    @Test
    fun thePicturesOfATrailGoWithItUnlessAnotherNeedsThem() = runTest {
        val other = trailElsewhere()
        val unknown = TileAddress(3, 1, 1)
        trailStore.stored = WatchTrailShelf().with(watchTrail()).with(watchTrail(hikeId = "twin")).with(other)
        store.pictures[unknown] = byteArrayOf(1)
        start()
        fetch()
        assertThat(store.pictures).doesNotContainKey(unknown)
        assertThat(store.pictures.keys).containsExactlyElementsIn((squares + WatchTrailMap(other).squares).distinct())

        trails.remove("hike-2")
        runCurrent()
        assertThat(store.pictures.keys).containsExactlyElementsIn(squares)

        trails.remove("twin")
        runCurrent()
        assertThat(store.pictures.keys).containsExactlyElementsIn(squares)

        trails.remove("hike-1")
        runCurrent()
        assertThat(store.pictures).isEmpty()
        assertThat(maps.held.value).isEmpty()
    }

    @Test
    fun aPictureNobodyNeedsOrFromElsewhereIsNotKept() = runTest {
        start()
        phone.isAnswering = false
        fetch()

        maps.receive(picture(TileAddress(16, 1, 1), byteArrayOf(1)))
        maps.receive(picture(squares.first(), byteArrayOf(1), from = "cloud-node"))
        maps.receive(WearableMessage(PHONE, WatchLinkPaths.TRAIL_MAP_PICTURE, "{".encodeToByteArray()))
        runCurrent()

        assertThat(store.pictures).isEmpty()
    }

    @Test
    fun aPictureThatDoesNotReadIsLetGoAndAskedForAgain() = runTest {
        start()
        fetch()
        phone.requests.clear()

        maps.discard(squares.first())
        fetch()

        assertThat(phone.requests.single().block.squares).containsExactly(squares.first())
        assertThat(maps.held.value).containsExactlyElementsIn(squares)
    }

    @Test
    fun aWatchWithNoRoomEndsTheRoundRatherThanFetchingForNothing() = runTest {
        store.failWrite = true
        trailStore.stored = WatchTrailShelf().with(watchTrail()).with(trailElsewhere())
        start()

        fetch()

        assertThat(phone.requests).hasSize(1)
        assertThat(maps.held.value).isEmpty()
    }

    private fun trailElsewhere(): WatchTrail = watchTrail(hikeId = "hike-2").let {
        it.copy(points = it.points.map { p -> p.copy(longitude = 9.0) })
    }

    private fun WatchTrailShelf.with(trail: WatchTrail): WatchTrailShelf =
        accept(trail, nowEpochMillis = 1L, followingHikeId = null, isRefresh = false).first

    private companion object {
        const val PHONE = "phone"
    }
}
