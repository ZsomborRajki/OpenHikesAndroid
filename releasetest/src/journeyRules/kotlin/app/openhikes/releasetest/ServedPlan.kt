package app.openhikes.releasetest

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/**
 * The closed network's answer to one request: what it sends, and how its log names the request.
 * [body] is sent as it is, already in [contentEncoding] when that is set.
 */
class ServedAnswer(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val label: String,
    val contentEncoding: String? = null
) {
    val isPlanned: Boolean get() = status == HTTP_OK

    companion object {
        const val HTTP_OK = 200
        const val HTTP_NOT_FOUND = 404
        const val HTTP_BAD_METHOD = 405
        const val HTTP_NOT_ACCEPTABLE = 406
        const val GZIP = "gzip"
    }
}

/**
 * What the release journey's closed network answers the app, decided with no device: the only
 * requests it plans for, each answered with what the journey then looks for on screen.
 *
 * - The tile server's manifest ([ServedManifest]), which names an archive no real manifest names.
 * - Any tile of that archive: one vector tile whose `earth` layer covers it whole ([EarthTile]),
 *   which the app's default style draws in its land color ([AppMapLook.DEFAULT_STYLE_LAND_RGB]). The
 *   app asks for it only once it has decoded the manifest, so the drawn land shows both.
 * - Open-Meteo's forecast ([ServedForecast]), whose temperature the weather badge shows. It is
 *   sent gzip-encoded, as Open-Meteo sends it to OkHttp, which asks for gzip on every request the
 *   app makes and inflates the answer itself: so the badge also shows that OkHttp's transparent
 *   gzip survives R8. A forecast request that does not accept gzip is refused (`406`).
 *
 * Anything else on those hosts is answered `404 Not Found` (the tiles of the manifest the app
 * carries among it), and any other host is never reached: the proxy refuses to tunnel to it
 * ([servesHost]). Both are logged ([ClosedNetworkLog]), so a journey that fails says what the app
 * asked for that was not planned.
 */
object ServedPlan {
    const val MANIFEST = "GET https://${ServedHosts.TILES}${ServedManifest.PATH}"
    const val TILE = "GET https://${ServedHosts.TILES}/${ServedManifest.BASEMAP_ARCHIVE}/{z}/{x}/{y}.mvt"
    const val FORECAST = "GET https://${ServedHosts.FORECAST}${ServedForecast.PATH}"

    private val TILE_PATH = Regex("""/${ServedManifest.BASEMAP_ARCHIVE}/\d{1,2}/\d{1,7}/\d{1,7}\.mvt""")

    fun servesHost(host: String): Boolean = host in ServedHosts.ALL

    /**
     * The answer to [method] [target] (a path with its query) on [host], at [nowEpochSeconds], to a
     * request whose `Accept-Encoding` says whether it [acceptsGzip].
     */
    fun answer(
        method: String,
        host: String,
        target: String,
        nowEpochSeconds: Long,
        acceptsGzip: Boolean
    ): ServedAnswer {
        val path = target.substringBefore('?')
        val label = "$method https://$host$path"
        return when {
            method != "GET" -> ServedAnswer(ServedAnswer.HTTP_BAD_METHOD, TEXT, NOT_PLANNED, label)
            host == ServedHosts.TILES && path == ServedManifest.PATH ->
                ServedAnswer(ServedAnswer.HTTP_OK, JSON, ServedManifest.JSON.toByteArray(), MANIFEST)
            host == ServedHosts.TILES && TILE_PATH.matches(path) ->
                ServedAnswer(ServedAnswer.HTTP_OK, MVT, EarthTile.BYTES, TILE)
            host == ServedHosts.FORECAST && path == ServedForecast.PATH && !acceptsGzip ->
                ServedAnswer(ServedAnswer.HTTP_NOT_ACCEPTABLE, TEXT, NOT_PLANNED, "$label without gzip")
            host == ServedHosts.FORECAST && path == ServedForecast.PATH -> ServedAnswer(
                ServedAnswer.HTTP_OK,
                JSON,
                gzip(ServedForecast.json(nowEpochSeconds).toByteArray()),
                FORECAST,
                contentEncoding = ServedAnswer.GZIP
            )
            else -> ServedAnswer(ServedAnswer.HTTP_NOT_FOUND, TEXT, NOT_PLANNED, label)
        }
    }

    /** Whether an `Accept-Encoding` header's [value] lists gzip (its quality values aside). */
    fun acceptsGzip(value: String?): Boolean = value.orEmpty().split(',').any { coding ->
        coding.substringBefore(';').trim().equals(ServedAnswer.GZIP, ignoreCase = true)
    }

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private const val JSON = "application/json"
    private const val MVT = "application/vnd.mapbox-vector-tile"
    private const val TEXT = "text/plain"
    private val NOT_PLANNED = "Not planned by the release journey's closed network\n".toByteArray()
}

/**
 * One Mapbox Vector Tile (v2) whose `earth` layer is a single polygon covering the whole tile and a
 * little beyond, as a basemap tile of open land is: the same bytes serve every tile address.
 */
object EarthTile {
    const val LAYER = "earth"
    const val EXTENT = 4096

    // Past every edge, so neighbouring tiles meet with no seam.
    const val BUFFER = 64

    val BYTES: ByteArray = encode()

    private fun encode(): ByteArray {
        val side = EXTENT + 2 * BUFFER
        // MoveTo the top left, LineTo the other three corners clockwise (y grows down), ClosePath.
        val geometry = listOf(
            command(MOVE_TO, 1), zigzag(-BUFFER), zigzag(-BUFFER),
            command(LINE_TO, 3), zigzag(side), zigzag(0), zigzag(0), zigzag(side), zigzag(-side), zigzag(0),
            command(CLOSE_PATH, 1)
        )
        val feature = Protobuf()
            .varint(FEATURE_TYPE, POLYGON)
            .packed(FEATURE_GEOMETRY, geometry)
        val layer = Protobuf()
            .varint(LAYER_VERSION, MVT_VERSION)
            .bytes(LAYER_NAME, LAYER.toByteArray())
            .bytes(LAYER_FEATURES, feature.toByteArray())
            .varint(LAYER_EXTENT, EXTENT)
        return Protobuf().bytes(TILE_LAYERS, layer.toByteArray()).toByteArray()
    }

    private fun command(id: Int, count: Int): Int = (id and COMMAND_MASK) or (count shl COMMAND_BITS)

    private fun zigzag(value: Int): Int = (value shl 1) xor (value shr INT_SIGN_SHIFT)

    private const val MOVE_TO = 1
    private const val LINE_TO = 2
    private const val CLOSE_PATH = 7
    private const val COMMAND_MASK = 0x7
    private const val COMMAND_BITS = 3
    private const val INT_SIGN_SHIFT = 31
    private const val POLYGON = 3
    private const val MVT_VERSION = 2
    private const val TILE_LAYERS = 3
    private const val LAYER_NAME = 1
    private const val LAYER_FEATURES = 2
    private const val LAYER_EXTENT = 5
    private const val LAYER_VERSION = 15
    private const val FEATURE_TYPE = 3
    private const val FEATURE_GEOMETRY = 4

    /** Just enough of the protobuf wire format to write a tile: varints and length-delimited fields. */
    private class Protobuf {
        private val out = ByteArrayOutputStream()

        fun varint(field: Int, value: Int): Protobuf = apply {
            writeVarint(field shl WIRE_TYPE_BITS or VARINT)
            writeVarint(value)
        }

        fun bytes(field: Int, value: ByteArray): Protobuf = apply {
            writeVarint(field shl WIRE_TYPE_BITS or LENGTH_DELIMITED)
            writeVarint(value.size)
            out.write(value)
        }

        fun packed(field: Int, values: List<Int>): Protobuf {
            val packed = Protobuf()
            values.forEach(packed::writeVarint)
            return bytes(field, packed.toByteArray())
        }

        fun toByteArray(): ByteArray = out.toByteArray()

        private fun writeVarint(value: Int) {
            var rest = value
            while (rest and SEVEN_BITS.inv() != 0) {
                out.write(rest and SEVEN_BITS or MORE_FOLLOWS)
                rest = rest ushr VARINT_GROUP_BITS
            }
            out.write(rest)
        }

        private companion object {
            const val WIRE_TYPE_BITS = 3
            const val VARINT = 0
            const val LENGTH_DELIMITED = 2
            const val SEVEN_BITS = 0x7F
            const val MORE_FOLLOWS = 0x80
            const val VARINT_GROUP_BITS = 7
        }
    }
}
