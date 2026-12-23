package app.openhikes.watch

import android.graphics.Bitmap
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchMapPicture
import app.openhikes.core.common.watch.WatchMapRequest
import app.openhikes.core.common.watch.WatchTrailMapCodec
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.TrailMapPictureRenderer
import app.openhikes.core.map.TrailMapPictureRequest
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WatchMapBlock
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.core.model.WatchTrailPackaging
import app.openhikes.core.model.WatchTrailPacking
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Draws the map behind a trail on the watch: the watch, which has no map and no internet access,
 * names a block of squares along a trail it was sent ([WatchTrailMap]), and the phone draws them in
 * one go off screen, cuts them apart, and sends each as a picture of its own.
 *
 * The map is the dark OpenHikes map, for a watch's black screen, from where every map picture comes
 * ([TrailMapPictureRenderer]): the downloaded maps first, then the map server while a connection is
 * allowed. A square that cannot be drawn is answered without a picture, so the watch goes on or
 * gives up rather than waiting.
 *
 * Only squares along the hike's own line are drawn, whatever was asked, and only for a nearby
 * watch: a request is no way to have the phone fetch any other map. Nothing is answered on a launch
 * whose library could not be opened ([LibraryStorage]), when every hike would read as gone.
 */
class WatchTrailMapDrawer @Inject constructor(
    private val link: WearableMessageLink,
    private val hikeRepository: HikeRepository,
    private val renderer: TrailMapPictureRenderer,
    private val libraryStorage: LibraryStorage,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    suspend fun answer(nodeId: String, request: WatchMapRequest) {
        if (!libraryStorage.isDurable() || !isNearby(nodeId)) return
        val hike = hikeRepository.observeHike(HikeId(request.hikeId)).first()
        val alongTrail = withContext(defaultDispatcher) { hike?.mapSquares().orEmpty() }
        val (drawable, others) = request.block.squares.partition { it in alongTrail }
        val isHeard = others.all { send(nodeId, WatchMapPicture(it, image = null)) }
        if (isHeard && drawable.isNotEmpty()) draw(nodeId, WatchMapBlock(drawable))
    }

    private suspend fun draw(nodeId: String, block: WatchMapBlock) {
        val drawing = renderer.render(
            TrailMapPictureRequest(block.view(), WalkShareMapLook.DARK, block.pixelWidth, block.pixelHeight)
        )
        try {
            // Stops at the first the watch does not take: it has gone out of reach.
            block.squares.all { square ->
                val image = drawing?.let { withContext(defaultDispatcher) { cut(it, block, square) } }
                send(nodeId, WatchMapPicture(square, image))
            }
        } finally {
            drawing?.recycle()
        }
    }

    /**
     * The squares of the trail as the watch works them out: from the same simplified line, which the
     * junctions along it play no part in.
     */
    private fun Hike.mapSquares(): Set<TileAddress> {
        val packing = WatchTrailPackaging.pack(
            hikeId = id.value,
            title = displayTitle,
            route = route,
            junctions = emptyList(),
            lengthMeters = distanceMeters,
            sentAtEpochMillis = 1L
        )
        return (packing as? WatchTrailPacking.Packed)?.let { WatchTrailMap(it.trail).squares.toSet() }.orEmpty()
    }

    private fun cut(drawing: Bitmap, block: WatchMapBlock, square: TileAddress): ByteArray? {
        val (left, top) = block.offsetOf(square)
        val side = WatchTrailMap.PICTURE_PIXELS
        val picture = Bitmap.createBitmap(drawing, left, top, side, side)
        val bytes = ByteArrayOutputStream()
        val isEncoded = picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, IMAGE_QUALITY, bytes)
        if (picture !== drawing) picture.recycle()
        return bytes.toByteArray().takeIf { isEncoded && it.size <= WatchTrailMapCodec.MAX_IMAGE_BYTES }
    }

    private suspend fun send(nodeId: String, picture: WatchMapPicture): Boolean {
        val payload = WatchTrailMapCodec.encodePicture(picture) ?: return false
        return isNearby(nodeId) && link.send(nodeId, WatchLinkPaths.TRAIL_MAP_PICTURE, payload)
    }

    private suspend fun isNearby(nodeId: String): Boolean = nodeId in link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)

    private companion object {
        /** About 8 KB a picture on average and 15 KB at most in the Alps, with path names still crisp. */
        const val IMAGE_QUALITY = 75
    }
}
