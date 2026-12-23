package app.openhikes.core.common.watch

import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchMapBlock
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The watch asking for the pictures of [block], ground along the line of the trail [hikeId]. */
data class WatchMapRequest(val hikeId: String, val block: WatchMapBlock)

/**
 * The phone's answer for one [square] of a request: its picture as an encoded image, or `null` when
 * the phone could not draw it now (no connection and no downloaded map, or a hike it no longer has).
 */
class WatchMapPicture(val square: TileAddress, val image: ByteArray?)

/**
 * The messages that carry the map behind a trail from the phone to the watch, one picture each: a
 * lost one costs that picture, which the watch asks for again. Strict like [WatchLinkCodec]: a
 * message from a mismatched version, with squares that are no block, or over size is ignored.
 */
object WatchTrailMapCodec {
    private const val SCHEMA_VERSION = 1
    private const val MAX_REQUEST_BYTES = 4 * 1024
    private const val MAX_ID_CHARACTERS = 128

    /** The largest encoded picture that crosses: in Base64 with its envelope it fits one message. */
    const val MAX_IMAGE_BYTES = 64 * 1024

    private val json = Json { ignoreUnknownKeys = true }

    fun encodeRequest(request: WatchMapRequest): ByteArray = json.encodeToString(
        MapRequestWire(
            schemaVersion = SCHEMA_VERSION,
            hikeId = request.hikeId,
            zoom = request.block.squares.first().z,
            squares = request.block.squares.flatMap { listOf(it.x, it.y) }
        )
    ).encodeToByteArray()

    fun decodeRequest(payload: ByteArray): WatchMapRequest? {
        val wire = payload.takeIf { it.size <= MAX_REQUEST_BYTES }
            ?.let { runCatching { json.decodeFromString<MapRequestWire>(it.decodeToString()) }.getOrNull() }
            ?.takeIf {
                it.schemaVersion == SCHEMA_VERSION &&
                    it.hikeId.isNotBlank() &&
                    it.hikeId.length <= MAX_ID_CHARACTERS &&
                    it.squares.size % 2 == 0
            } ?: return null
        val block = WatchMapBlock(wire.squares.chunked(2) { (x, y) -> TileAddress(wire.zoom, x, y) })
        return if (block.isConsistent) WatchMapRequest(wire.hikeId, block) else null
    }

    /** The message, or `null` for a picture over [MAX_IMAGE_BYTES]. */
    fun encodePicture(picture: WatchMapPicture): ByteArray? {
        val image = picture.image
        if (image != null && image.size > MAX_IMAGE_BYTES) return null
        return json.encodeToString(
            MapPictureWire(
                schemaVersion = SCHEMA_VERSION,
                zoom = picture.square.z,
                x = picture.square.x,
                y = picture.square.y,
                data = image?.let(Base64.getEncoder()::encodeToString)
            )
        ).encodeToByteArray()
    }

    fun decodePicture(payload: ByteArray): WatchMapPicture? {
        val wire = payload.takeIf { it.size <= WatchLinkCodec.MAX_TRAIL_PAYLOAD_BYTES }
            ?.let { runCatching { json.decodeFromString<MapPictureWire>(it.decodeToString()) }.getOrNull() }
            ?.takeIf { it.schemaVersion == SCHEMA_VERSION } ?: return null
        val square = TileAddress(wire.zoom, wire.x, wire.y)
        val image = wire.data?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val isWhole = wire.data == null || (image != null && image.size in 1..MAX_IMAGE_BYTES)
        return if (square.isValid && isWhole) WatchMapPicture(square, image) else null
    }
}

@Serializable
private data class MapRequestWire(val schemaVersion: Int, val hikeId: String, val zoom: Int, val squares: List<Int>)

@Serializable
private data class MapPictureWire(
    val schemaVersion: Int,
    val zoom: Int,
    val x: Int,
    val y: Int,
    val data: String? = null
)
