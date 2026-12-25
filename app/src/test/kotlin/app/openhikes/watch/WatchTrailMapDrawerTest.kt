package app.openhikes.watch

import android.app.Application
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchMapPicture
import app.openhikes.core.common.watch.WatchMapRequest
import app.openhikes.core.common.watch.WatchTrailMapCodec
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WatchMapBlock
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.core.model.WatchTrailPackaging
import app.openhikes.core.model.WatchTrailPacking
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailMapPictureRenderer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchTrailMapDrawerTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf(WATCH))
    }
    private val route = (0..20).map { RouteCoordinate(46.0 + it / 1_000.0, 8.0 + (it % 3) / 1_000.0) }
    private val hike = Hike(
        id = HikeId("hike-1"),
        title = "Ridge",
        distanceMeters = RouteProfile.from(route).totalDistanceMeters,
        dateEpochMillis = 0L,
        route = route
    )
    private val renderer = FakeTrailMapPictureRenderer().apply { drawsMaps = true }

    /** The first block of the trail as a watch works it out from the trail it was sent. */
    private val block: WatchMapBlock = run {
        val packed = WatchTrailPackaging.pack(
            hikeId = "hike-1",
            title = "Ridge",
            route = hike.route,
            junctions = emptyList(),
            lengthMeters = hike.distanceMeters,
            sentAtEpochMillis = 5L
        )
        WatchMapBlock.of(WatchTrailMap((packed as WatchTrailPacking.Packed).trail).squares).first()
    }

    private fun TestScope.drawer(libraryStorage: LibraryStorage = LibraryStorage.Durable) = WatchTrailMapDrawer(
        link = link,
        hikeRepository = FakeHikeRepository(listOf(hike)),
        renderer = renderer,
        libraryStorage = libraryStorage,
        defaultDispatcher = StandardTestDispatcher(testScheduler)
    )

    private fun answers(): List<WatchMapPicture> = link.sentTo(WatchLinkPaths.TRAIL_MAP_PICTURE).map {
        checkNotNull(WatchTrailMapCodec.decodePicture(it.payload))
    }

    @Test
    fun aBlockIsDrawnInOneDarkPictureAndSentSquareBySquare() = runTest {
        drawer().answer(WATCH, WatchMapRequest("hike-1", block))

        val request = renderer.requests.single()
        assertThat(request.look).isEqualTo(WalkShareMapLook.DARK)
        assertThat(request.pixelWidth to request.pixelHeight).isEqualTo(block.pixelWidth to block.pixelHeight)
        assertThat(answers().map { it.square }).containsExactlyElementsIn(block.squares).inOrder()
        for (answer in answers()) {
            val image = checkNotNull(answer.image)
            val picture = BitmapFactory.decodeByteArray(image, 0, image.size)
            assertThat(picture.width to picture.height).isEqualTo(
                WatchTrailMap.PICTURE_PIXELS to WatchTrailMap.PICTURE_PIXELS
            )
        }
    }

    @Test
    fun aMapThatCannotBeHadIsAnsweredWithoutPictures() = runTest {
        renderer.drawsMaps = false

        drawer().answer(WATCH, WatchMapRequest("hike-1", block))

        assertThat(answers().map { it.square }).containsExactlyElementsIn(block.squares)
        assertThat(answers().mapNotNull { it.image }).isEmpty()
    }

    /** A request is no way to have the phone fetch any other map, nor one of a hike it has not. */
    @Test
    fun groundThatIsNotAlongTheHikeIsNeverDrawn() = runTest {
        val elsewhere = WatchMapBlock(listOf(TileAddress(16, 100, 100)))

        drawer().answer(WATCH, WatchMapRequest("hike-1", elsewhere))
        drawer().answer(WATCH, WatchMapRequest("deleted", block))

        assertThat(renderer.requests).isEmpty()
        assertThat(answers().map { it.square }).containsExactlyElementsIn(elsewhere.squares + block.squares)
        assertThat(answers().mapNotNull { it.image }).isEmpty()
    }

    @Test
    fun onlyANearbyWatchIsAnsweredAndNothingFromALibraryThatDidNotOpen() = runTest {
        drawer().answer("far-node", WatchMapRequest("hike-1", block))
        drawer(LibraryStorage { LibraryStorageState.TEMPORARY }).answer(WATCH, WatchMapRequest("hike-1", block))

        assertThat(renderer.requests).isEmpty()
        assertThat(link.sent).isEmpty()
    }

    private companion object {
        const val WATCH = "watch-node"
    }
}
