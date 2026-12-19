package app.openhikes.core.map

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleKind
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.maplibre.compose.resource.MapResourceKind

/**
 * The maps the hiker is to be told cannot load because their servers refuse them, as the map's own
 * requests hear it. What [MapBasemapCoordinator] turns into the notice that the map drawn cannot
 * load. Only map ids ([app.openhikes.core.model.MapStyleId]) leave here: never a URL, a key or a
 * header.
 */
interface MapTileRefusals {
    /** The ids of the maps to tell of now; empty while every map can load. */
    val refusedStyleIds: StateFlow<Set<String>>
}

/**
 * Hears the status of every answer a server gives the map, where it is first known: in
 * [MapHttpFetcher], through which every request MapLibre makes of a server goes (the requests of
 * [MapHttpResources], and of [KeptRasterTiles] for a map whose tiles are kept). From those it
 * decides which maps the hiker is told are refused.
 *
 * **Which map.** An answer belongs to the catalog map its address begins with: a raster map's tile
 * address up to its first placeholder (OpenStreetMap, Stadia Outdoors, Stamen Terrain and
 * Thunderforest Outdoors each have their own), and OpenFreeMap's server for OpenFreeMap. Answers
 * for anything else are not heard. The OpenHikes maps' tiles never come this way: they come from
 * OpenHikes's own server through the app's vector tile client, so this says nothing about them.
 *
 * **What counts as refused.** Only a server's answer: a request never sent (no connection, Data
 * Saver, a Pro map that is locked) and a request that got no answer (a lost connection, a timeout)
 * say nothing either way, nor does a server error (5xx). Of the answers:
 *
 * - *Refused*: 401 and 403, outright, and 429, a rate limit, to a tile, a style or a TileJSON. A
 *   style or TileJSON counts as [REFUSALS_TO_TELL] tiles, since nothing of the map draws without
 *   it; a sprite, an image or glyphs count for nothing, since the map draws without them.
 * - *Served*: any 2xx, a 304 and a 404 to a tile (a tile the server has none of, outside its
 *   coverage, is drawn empty: the server is answering). Only a tile shows the map drawing: a style
 *   that comes through while its tiles are refused does not.
 * - A refusal of a request for a copy MapLibre already drew counts for nothing: MapLibre only asks
 *   whether that copy changed, and keeps drawing it whatever the answer. So a map drawing from its
 *   ambient cache where the hiker looks says nothing; once tiles it has no copy of are refused
 *   (panning past what it holds) they count. A hike's kept tiles answer only when the network
 *   cannot (see [KeptRasterTiles]), never after a refusal, so with no signal nothing is asked,
 *   nothing counts, and the kept map draws.
 *
 * **When a map is refused.** Refusals of one map make a run, which a single served tile of that map
 * ends. A run tells once it holds [REFUSALS_TO_TELL] refusals and either that many were outright
 * (401, 403: a server that answers so means it, and MapLibre asks no tile twice), or its refusals
 * have gone on for [RATE_LIMIT_HOLD_MILLIS] with nothing served in between, measured from its first
 * refusal to its latest. A 429 is often brief: a burst of them while panning fast tells nothing,
 * and a map is said to be refused only if they are still coming that long after. Nothing is
 * judged on a timer: until the map asks again (when the hiker moves it), the run waits.
 *
 * **Once.** A map is told of once each time it is put on screen ([onMapShown]): it stays told until
 * a tile of it is served, and is not told again while it stays on screen, even if its tiles are
 * refused again (a server that lets some through would otherwise make the notice come and go).
 * Putting it on screen again, by switching to another map and back or by coming back online to a
 * map that could not draw offline, judges it afresh by its new answers; the same map drawn again,
 * as when the screen rotates, or kept on screen through a lost connection, is not put on screen
 * again. What the hiker closes stays closed for the session ([RefusedMapPolicy]). Everything is
 * kept in memory, for this run of the app; nothing is saved, sent or logged.
 */
@Singleton
internal class MapTileRefusalWatch @Inject constructor(private val clock: OpenHikesClock) : MapTileRefusals {
    private val lock = Any()
    private val runs = mutableMapOf<String, Run>()
    private val toldThisShowing = mutableSetOf<String>()
    private var shownStyleId: String? = null
    private val refused = MutableStateFlow<Set<String>>(emptySet())

    override val refusedStyleIds: StateFlow<Set<String>> = refused.asStateFlow()

    /** The address each map's requests begin with, longest first. */
    private val addresses: List<Pair<String, String>> = MapStyleCatalog.all
        .mapNotNull { style -> requestAddress(style)?.let { it to style.id } }
        .sortedByDescending { it.first.length }

    /** A server answered [request] with [status]. */
    fun onAnswer(request: MapHttpRequest, status: Int) {
        val answer = answerOf(request, status) ?: return
        val styleId = styleOf(request.url) ?: return
        synchronized(lock) {
            if (answer == Answer.SERVED) {
                runs.remove(styleId)
                if (styleId in refused.value) refused.update { it - styleId }
            } else {
                val now = clock.monotonicMillis()
                val run = runs.getOrPut(styleId) { Run(firstAtMillis = now) }
                val weight = if (request.kind == MapResourceKind.Tile) 1 else REFUSALS_TO_TELL
                run.refusals += weight
                if (answer == Answer.REFUSED) run.outright += weight
                run.latestAtMillis = now
                if (run.tells() && toldThisShowing.add(styleId)) refused.update { it + styleId }
            }
        }
    }

    /**
     * The map draws [styleId] from its server, or, with `null`, nothing from a server (an OpenHikes
     * map, or an online map that cannot draw offline). Another map than before is judged afresh.
     */
    fun onMapShown(styleId: String?) {
        synchronized(lock) {
            if (styleId == shownStyleId) return
            shownStyleId = styleId
            runs.clear()
            toldThisShowing.clear()
            refused.value = emptySet()
        }
    }

    private fun styleOf(url: String): String? =
        addresses.firstOrNull { (address, _) -> url.startsWith(address) }?.second

    private enum class Answer { SERVED, REFUSED, RATE_LIMITED }

    private class Run(val firstAtMillis: Long) {
        var refusals = 0
        var outright = 0
        var latestAtMillis = firstAtMillis

        fun tells(): Boolean = outright >= REFUSALS_TO_TELL ||
            (refusals >= REFUSALS_TO_TELL && latestAtMillis - firstAtMillis >= RATE_LIMIT_HOLD_MILLIS)
    }

    companion object {
        /**
         * Refused tiles, with none served in between, before a map is said to be refused. A screen of
         * a raster map asks for more than this (with the coarser tiles MapLibre fetches first to fill
         * in), so a map refused outright tells as soon as it loads, while a stray refusal does not.
         */
        const val REFUSALS_TO_TELL = 4

        /** How long rate limits must go on, with nothing served, before they tell. */
        const val RATE_LIMIT_HOLD_MILLIS = 30_000L

        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private val HTTP_SUCCESS = 200..299

        /** The kinds of request the whole map hangs on; a sprite, an image or glyphs are not among them. */
        private val MAP_KINDS = setOf(MapResourceKind.Tile, MapResourceKind.Style, MapResourceKind.Source)

        /** What [status] says of [request]'s map, or `null` when it says nothing. */
        private fun answerOf(request: MapHttpRequest, status: Int): Answer? {
            val refusal = when (status) {
                HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> Answer.REFUSED
                MapHttpResponse.HTTP_TOO_MANY_REQUESTS -> Answer.RATE_LIMITED
                else -> null
            }
            val served = status in HTTP_SUCCESS ||
                status == MapHttpResponse.HTTP_NOT_MODIFIED ||
                status == MapHttpResponse.HTTP_NOT_FOUND
            return when {
                request.kind !in MAP_KINDS -> null
                refusal != null -> refusal.takeUnless { request.hasDrawnCopy }
                served && request.kind == MapResourceKind.Tile -> Answer.SERVED
                else -> null
            }
        }

        /**
         * Where every request of [style] begins, without its key: a raster map's tile address up to
         * its first placeholder, a vector style's server; `null` for a map not fetched this way.
         */
        private fun requestAddress(style: MapStyle): String? {
            val template = style.urlTemplate ?: return null
            val server = template.substringBefore("://") + "://" + template.substringAfter("://").substringBefore('/')
            return when (style.kind) {
                MapStyleKind.RASTER_TILES -> template.substringBefore('{')
                MapStyleKind.REMOTE_VECTOR_STYLE -> "$server/"
                MapStyleKind.OPENHIKES_VECTOR -> null
            }
        }
    }
}
