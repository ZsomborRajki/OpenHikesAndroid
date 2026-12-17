package app.openhikes.core.common.hikingroutes

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.RouteNetwork
import java.text.BreakIterator
import java.util.Locale

/**
 * The small sign the hiking-routes layer draws along a route: the route's waymark, drawn from its
 * `osmc:symbol` ([OsmcSymbol]), or, for a route with no waymark the layer draws, its number or what
 * stands in for one (see [reference]) in a white box. Either is framed in the color of the route's
 * [network], as Waymarked Trails frames one (`WaymarkSign.swift` on iOS).
 *
 * [network] is never [RouteNetwork.OTHER]: a route outside OpenStreetMap's scheme is a local one
 * here, so two routes with the same waymark share one sign whichever of the two they are.
 */
data class WaymarkSign(val network: RouteNetwork, val content: Content) {
    /** What a sign shows. */
    sealed interface Content {
        /** The route's number, or what stands in for one: see [WaymarkSign.reference]. */
        data class Reference(val text: String) : Content

        /** The waymark itself. */
        data class Symbol(val symbol: OsmcSymbol) : Content
    }

    /** The words the sign carries, or `null` for a waymark with none. */
    val text: String?
        get() = when (content) {
            is Content.Reference -> content.text
            is Content.Symbol -> content.symbol.text
        }

    companion object {
        /** A sign's height in tile pixels, and its width with no text. */
        const val SIDE = 16.0

        /** How much of a name stands in for a number. */
        const val MAXIMUM_REFERENCE_LENGTH = 5

        /**
         * The most characters a sign's text may have: about as wide as a sign is drawn. A longer
         * number is left without a sign rather than cut, because half a number is a different
         * number and two routes would share one sign.
         */
        const val MAXIMUM_SIGN_CHARACTERS = 8

        /**
         * The sign a route's tags make: its waymark when its `osmc:symbol` names one the layer
         * draws, and otherwise its number; or `null` for a route with neither, no name, or a
         * number too long to draw whole or piled with combining marks.
         */
        fun from(tags: Map<String, String>): WaymarkSign? {
            val network = maxOf(RouteNetwork.fromTag(tags[NETWORK_TAG]), RouteNetwork.LOCAL)
            val content = OsmcSymbol.parse(tags[OSMC_SYMBOL_TAG])?.let(Content::Symbol)
                ?: reference(tags)
                    ?.takeIf { characterCount(it) <= MAXIMUM_SIGN_CHARACTERS }
                    ?.takeUnless { OsmcSymbol.hasStackedMarks(it, MAXIMUM_SIGN_CHARACTERS) }
                    ?.let(Content::Reference)
            return content?.let { WaymarkSign(network = network, content = it) }
        }

        /**
         * What a route is called on its sign: its `ref` without the spaces, whole, or (with no
         * `ref`) its name when that is short enough, the capitals and digits of a longer one, and
         * the start of a name with fewer than two of those, cut to [MAXIMUM_REFERENCE_LENGTH].
         */
        fun reference(tags: Map<String, String>): String? {
            val ref = tags[REF_TAG]?.filterNot { it.isWhitespace() }?.takeIf { it.isNotEmpty() }
            val name = tags[NAME_TAG]?.trim()?.takeIf { it.isNotEmpty() }
            return ref ?: name?.let(::nameReference)
        }

        private fun nameReference(name: String): String? {
            if (characterCount(name) <= MAXIMUM_REFERENCE_LENGTH) return name
            val initials = name.filter { it.isUpperCase() || it.isDigit() }
            val stem = if (initials.length > 1) initials else name.filterNot { it.isWhitespace() }
            return BoundedText.bounded(stem, referenceBound)
        }

        /** Extended grapheme clusters, as a hiker counts the characters of a name. */
        private fun characterCount(text: String): Int {
            val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
            iterator.setText(text)
            var count = 0
            while (iterator.next() != BreakIterator.DONE) count += 1
            return count
        }

        private val referenceBound = TextBound(MAXIMUM_REFERENCE_LENGTH)

        private const val REF_TAG = "ref"
        private const val NAME_TAG = "name"
        private const val NETWORK_TAG = "network"
        private const val OSMC_SYMBOL_TAG = "osmc:symbol"
    }
}
