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
            val entries = imageId.takeIf { it.startsWith(PREFIX) }
                ?.removePrefix(PREFIX)
                ?.split(SEPARATOR)
                ?.takeIf { it.size <= MAXIMUM_SIGNS }
            val signs = entries?.map(::sign)
            return signs?.takeIf { it.all { sign -> sign != null } }?.let { HikingRouteSignRow(it.filterNotNull()) }
        }

        private fun sign(entry: String): WaymarkSign? {
            val network = entry.firstOrNull()?.digitToIntOrNull()
                ?.let(RouteNetwork::fromRank)
                ?.takeIf { it != RouteNetwork.OTHER }
            val reference = runCatching { URLDecoder.decode(entry.drop(1), Charsets.UTF_8) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
            return if (network != null && reference != null) WaymarkSign(network, reference) else null
        }
    }
}
