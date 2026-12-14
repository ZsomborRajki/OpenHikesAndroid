package app.openhikes.core.map

import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.RouteNetwork
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The signs one hiking-routes line shows side by side, and the MapLibre image id that names them.
 *
 * The id spells the signs out (`hiking-route-signs:3E4~2412`, each a network rank and the
 * URL-encoded reference), so a symbol layer asks for `image(feature["signs_…"])` and
 * [HikingRouteSignRenderer] draws whatever id MapLibre finds missing, with no table of signs to
 * keep in step with the squares in memory.
 */
internal data class HikingRouteSignRow(val signs: List<WaymarkSign>) {
    val imageId: String
        get() = PREFIX + signs.joinToString(SEPARATOR) { sign ->
            "${sign.network.rank}${URLEncoder.encode(sign.reference, Charsets.UTF_8)}"
        }

    companion object {
        private const val PREFIX = "hiking-route-signs:"
        private const val SEPARATOR = "~"
        private const val MAXIMUM_SIGNS = 10

        /** The row [imageId] names, or `null` for an id that is not one of the layer's. */
        fun fromImageId(imageId: String): HikingRouteSignRow? {
            if (!imageId.startsWith(PREFIX)) return null
            val entries = imageId.removePrefix(PREFIX).split(SEPARATOR)
            if (entries.size > MAXIMUM_SIGNS) return null
            val signs = entries.map { entry ->
                val network = entry.firstOrNull()?.digitToIntOrNull()?.let(RouteNetwork::fromRank)
                val reference = runCatching { URLDecoder.decode(entry.drop(1), Charsets.UTF_8) }.getOrNull()
                if (network == null || reference.isNullOrEmpty() || network == RouteNetwork.OTHER) return null
                WaymarkSign(network = network, reference = reference)
            }
            return HikingRouteSignRow(signs)
        }
    }
}
