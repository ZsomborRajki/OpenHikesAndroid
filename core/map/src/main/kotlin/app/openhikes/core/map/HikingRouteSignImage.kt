package app.openhikes.core.map

import app.openhikes.core.common.hikingroutes.OsmcSymbol
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.RouteNetwork
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The MapLibre image id one hiking-routes sign is asked for by.
 *
 * The id spells the sign out (`hiking-route-sign:3r412` for a number, `hiking-route-sign:1s…` for a
 * waymark: a network rank, then the URL-encoded number or the waymark's [OsmcSymbol.canonicalTag]),
 * so a symbol layer asks for `image(feature["sign"])` and [HikingRouteSignRenderer] draws whatever
 * id MapLibre finds missing, with no table of signs to keep in step with the squares in memory.
 *
 * **One image a sign, never a row.** A map holds as many images as different signs it has shown,
 * which a waymark's canonical tag keeps to one a look, and MapLibre keeps each until the style is
 * replaced, as choosing another map does. A row of signs as one image, as this layer drew them
 * first, was one image for every different set of routes sharing a way.
 */
internal object HikingRouteSignImage {
    private const val PREFIX = "hiking-route-sign:"
    private const val REFERENCE = 'r'
    private const val SYMBOL = 's'

    /** The longest id read back: a sign's id is far shorter, so a longer one is not the layer's. */
    private const val MAXIMUM_ID_LENGTH = 256

    fun id(sign: WaymarkSign): String = when (val content = sign.content) {
        is WaymarkSign.Content.Reference -> "$PREFIX${sign.network.rank}$REFERENCE${encode(content.text)}"
        is WaymarkSign.Content.Symbol -> "$PREFIX${sign.network.rank}$SYMBOL${encode(content.symbol.canonicalTag)}"
    }

    /** The sign [imageId] names, or `null` for an id that is not one of the layer's. */
    fun sign(imageId: String): WaymarkSign? {
        if (!imageId.startsWith(PREFIX) || imageId.length > MAXIMUM_ID_LENGTH) return null
        val entry = imageId.removePrefix(PREFIX)
        val network = entry.firstOrNull()?.digitToIntOrNull()
            ?.let(RouteNetwork::fromRank)
            ?.takeIf { it != RouteNetwork.OTHER }
            ?: return null
        val text = runCatching { URLDecoder.decode(entry.drop(2), Charsets.UTF_8) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val content = when (entry.getOrNull(1)) {
            REFERENCE -> WaymarkSign.Content.Reference(text)
            SYMBOL -> OsmcSymbol.parse(text)?.let(WaymarkSign.Content::Symbol)
            else -> null
        }
        return content?.let { WaymarkSign(network, it) }
    }

    private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8)
}
