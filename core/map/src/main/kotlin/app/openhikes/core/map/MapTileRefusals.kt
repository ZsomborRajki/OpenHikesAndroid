package app.openhikes.core.map

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleKind
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    /**
     * The map the hiker has on screen is [styleId] (their choice, as drawn: a locked Pro choice is
     * the free map it draws), with requests to its server [requestsAllowed] or not. Said again
     * whenever either changes; what it means is [MapRefusalTelling]'s.
     */
    fun onMapShown(styleId: String, requestsAllowed: Boolean)
}

/**
 * When a map heard to be refused is told of: the rule [MapTileRefusalWatch] and the test fake of
 * [MapTileRefusals] share, so a test through the fake tells and withdraws as the app does. Not
 * thread-safe: its owner locks.
 *
 * - **A showing.** A map is told of once each time the hiker puts it on screen: by choosing it (a
 *   switch to another map and back is two showings), or at a new launch. Nothing the renderer does
 *   with it starts a showing: not drawing it again after a rotation, not a lost connection and its
 *   return, not the downloaded map standing in for it offline. Only the map on screen is told of.
 * - **Withdrawn.** The notice goes when the map's tiles come through, or when requests to its server
 *   stop being allowed (no connection, Data Saver): then nothing is asked, so nothing is refused,
 *   and the map draws what it holds (what it drew this session, a hike's kept tiles) or the offline
 *   notices speak. Either way the showing's one telling is spent: it is not told again until the
 *   hiker puts the map on screen again, so a connection that comes and goes, or a server that lets
 *   some tiles through, never makes the notice come and go.
 */
class MapRefusalTelling {
    private val refused = MutableStateFlow<Set<String>>(emptySet())
    private var told = false

    /** The ids of the maps told of now: the map on screen, or none. */
    val refusedStyleIds: StateFlow<Set<String>> = refused.asStateFlow()

    /** The map on screen, or `null` before the first is shown. */
    var shownStyleId: String? = null
        private set

    var requestsAllowed: Boolean = true
        private set

    /** The hiker has [styleId] on screen; `true` when that starts a new showing. */
    fun show(styleId: String, requestsAllowed: Boolean): Boolean {
        val another = styleId != shownStyleId
        if (another) {
            shownStyleId = styleId
            told = false
            refused.value = emptySet()
        }
        this.requestsAllowed = requestsAllowed
        if (!requestsAllowed) refused.value = emptySet()
        return another
    }

    /** Whether [styleId] may be told of now: it is on screen, can be asked for, and was not told of. */
    fun mayTell(styleId: String): Boolean = styleId == shownStyleId && requestsAllowed && !told

    /** Tells of [styleId] if [mayTell] allows; `true` when it did. */
    fun tell(styleId: String): Boolean {
        if (!mayTell(styleId)) return false
        told = true
        refused.value = setOf(styleId)
        return true
    }

    /** [styleId]'s tiles came through: its notice goes, and the telling stays spent. */
    fun withdraw(styleId: String) {
        if (styleId in refused.value) refused.value = emptySet()
    }
}

/**
 * Hears the status of every answer a server gives the map, where it is first known: in
 * [MapHttpFetcher], through which every request MapLibre makes of a server goes (the requests of
 * [MapHttpResources], and of [KeptRasterTiles] for a map whose tiles are kept). From those it
 * decides when the map on screen is told of as refused, by [MapRefusalTelling]'s rule.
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
 * - *Served*: any 2xx, a 304, and a 404 to a tile. A 404 is a tile the server has none of (outside
 *   its coverage, past its deepest zoom), drawn empty; it is no drawn tile, but the server checked
 *   this client and answered it, which a server refusing the client does not do, so it ends a run
 *   of refusals as a tile does. Only a tile shows the map drawing: a style that comes through while
 *   its tiles are refused does not.
 * - A refusal of a request for a copy MapLibre already drew counts for nothing: MapLibre only asks
 *   whether that copy changed, and keeps drawing it whatever the answer. So a map drawing from its
 *   ambient cache where the hiker looks says nothing; once tiles it has no copy of are refused
 *   (panning past what it holds) they count. A hike's kept tiles answer only when the network
 *   cannot (see [KeptRasterTiles]), never after a refusal, so with no signal nothing is asked,
 *   nothing counts, and the kept map draws.
 *
 * **A run.** Refusals of one map make a run, judged by three rules:
 *
 * - *Ordered by when each request was sent*, not when it was answered ([onSent] numbers them as they
 *   go out). A served tile ends the run only if its request went out after the run's first refused
 *   one: a slow answer to a request sent before the refusals began is older news, and neither ends
 *   the run nor withdraws its notice. A refusal of a request sent before the latest served one is
 *   older news too, and counts for nothing. A served tile sent later ends the run however late it
 *   is answered.
 * - *Bounded in time*: a refusal more than [RUN_GAP_MILLIS] after the run's latest one starts a new
 *   run. Refusals that far apart (a few while panning, another an hour later) are not one refusal.
 * - *Held before it is told*: a run that would tell is told only once it has held [TELL_HOLD_MILLIS]
 *   with nothing served, checked once then on the injected clock's timeline. A tile served in that
 *   moment cancels it, so nothing flashes up and nothing spends the showing's one telling on it.
 *
 * **When a run tells.** Once it holds [REFUSALS_TO_TELL] refusals and either
 *
 * - that many were outright (401, 403: a server that answers so means it, and MapLibre asks no tile
 *   twice), or
 * - its refusals have gone on for [RATE_LIMIT_HOLD_MILLIS] from its first to its latest. A 429 is
 *   often brief: a burst of them while panning fast tells nothing, and a map is said to be refused
 *   only if they are still coming that long after; or
 * - nothing of the map has been served this showing, and [RATE_LIMIT_HOLD_MILLIS] pass from its
 *   first refusal with nothing served: a map that never drew a tile and whose whole first screen
 *   was limited (an account over its quota) is told then, though the hiker does not move it and
 *   MapLibre asks those tiles no more. That one delayed check is the only time a run is judged
 *   without an answer; nothing is ever asked of a server to find out.
 *
 * Everything is kept in memory, for this run of the app; nothing is saved, sent or logged. Each
 * answer costs one lock and a few comparisons, with no disk and nothing on the main thread.
 */
@Singleton
internal class MapTileRefusalWatch @Inject constructor(
    private val clock: OpenHikesClock,
    @ApplicationScope private val scope: CoroutineScope
) : MapTileRefusals {
    private val lock = Any()
    private val sent = AtomicLong()
    private val telling = MapRefusalTelling()
    private val runs = mutableMapOf<String, Run>()

    /** Per map, the number of the latest-sent request that was served. */
    private val latestServed = mutableMapOf<String, Long>()

    override val refusedStyleIds: StateFlow<Set<String>> = telling.refusedStyleIds

    /** Numbers a request as it goes out, for [onAnswer]: later requests get greater numbers. */
    fun onSent(): Long = sent.incrementAndGet()

    /** A server answered [request], sent as number [sentAs] ([onSent]), with [status]. */
    fun onAnswer(request: MapHttpRequest, status: Int, sentAs: Long = onSent()) {
        val answer = answerOf(request, status) ?: return
        val styleId = styleOf(request.url) ?: return
        synchronized(lock) {
            if (answer == Answer.SERVED) served(styleId, sentAs) else refused(styleId, request, answer, sentAs)
        }
    }

    override fun onMapShown(styleId: String, requestsAllowed: Boolean) {
        synchronized(lock) {
            val wasAllowed = telling.requestsAllowed
            if (telling.show(styleId, requestsAllowed)) {
                // Another map: what was heard of any other is forgotten. What was heard of this one
                // in the moment before it was said to be shown stays, as its first answers may come
                // first.
                runs.keys.filter { it != styleId }.forEach { dropRun(it) }
                latestServed.keys.retainAll(setOf(styleId))
            }
            if (!requestsAllowed && wasAllowed) {
                // Nothing is asked now: a run does not carry across the time without requests.
                runs.keys.toList().forEach { dropRun(it) }
            }
            val run = runs[styleId] ?: return
            if (clock.monotonicMillis() - run.latestAtMillis > RUN_GAP_MILLIS) {
                dropRun(styleId)
            } else {
                consider(styleId, run)
            }
        }
    }

    private fun served(styleId: String, sentAs: Long) {
        latestServed[styleId] = maxOf(latestServed[styleId] ?: 0L, sentAs)
        val run = runs[styleId]
        // A slow answer to a request sent before the refusals began is older news than they are.
        if (run != null && sentAs < run.firstSent) return
        dropRun(styleId)
        telling.withdraw(styleId)
    }

    private fun refused(styleId: String, request: MapHttpRequest, answer: Answer, sentAs: Long) {
        if (sentAs < (latestServed[styleId] ?: 0L)) return
        val now = clock.monotonicMillis()
        val current = runs[styleId]?.takeIf { now - it.latestAtMillis <= RUN_GAP_MILLIS }
        if (current == null) dropRun(styleId)
        val run = current ?: Run(firstSent = sentAs, firstAtMillis = now).also { runs[styleId] = it }
        val weight = if (request.kind == MapResourceKind.Tile) 1 else REFUSALS_TO_TELL
        run.firstSent = minOf(run.firstSent, sentAs)
        run.refusals += weight
        if (answer == Answer.REFUSED) run.outright += weight
        run.latestAtMillis = now
        consider(styleId, run)
    }

    /** Schedules the one check that tells of [run], if it would tell and nothing is served first. */
    private fun consider(styleId: String, run: Run) {
        val now = clock.monotonicMillis()
        val tellAt = when {
            !telling.mayTell(styleId) || run.refusals < REFUSALS_TO_TELL -> null
            run.outright >= REFUSALS_TO_TELL || run.lasted() -> now + TELL_HOLD_MILLIS
            styleId !in latestServed -> run.firstAtMillis + RATE_LIMIT_HOLD_MILLIS
            else -> null
        }
        val pendingAt = run.checkAtMillis
        if (tellAt != null && (pendingAt == null || tellAt < pendingAt)) {
            run.check?.cancel()
            run.checkAtMillis = tellAt
            run.check = scope.launch {
                delay(tellAt - now)
                synchronized(lock) { judge(styleId, run) }
            }
        }
    }

    private fun judge(styleId: String, run: Run) {
        // Ended (a tile served), replaced (a gap), or forgotten (another map, no requests) since.
        if (runs[styleId] !== run) return
        run.check = null
        run.checkAtMillis = null
        val tells = run.outright >= REFUSALS_TO_TELL || run.lasted() || styleId !in latestServed
        if (tells) telling.tell(styleId)
    }

    private fun dropRun(styleId: String) {
        runs.remove(styleId)?.check?.cancel()
    }

    private fun styleOf(url: String): String? =
        addresses.firstOrNull { (address, _) -> url.startsWith(address) }?.second

    private enum class Answer { SERVED, REFUSED, RATE_LIMITED }

    private class Run(var firstSent: Long, val firstAtMillis: Long) {
        var refusals = 0
        var outright = 0
        var latestAtMillis = firstAtMillis
        var check: Job? = null
        var checkAtMillis: Long? = null

        fun lasted(): Boolean = latestAtMillis - firstAtMillis >= RATE_LIMIT_HOLD_MILLIS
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

        /**
         * How long a run that would tell must hold, with nothing served, before it is told: long
         * enough for the rest of a screen's answers to come in, short next to a hiker reading.
         */
        const val TELL_HOLD_MILLIS = 3_000L

        /** The longest pause between two refusals of one run; a later one starts a new run. */
        const val RUN_GAP_MILLIS = 60_000L

        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private val HTTP_SUCCESS = 200..299

        /** The kinds of request the whole map hangs on; a sprite, an image or glyphs are not among them. */
        private val MAP_KINDS = setOf(MapResourceKind.Tile, MapResourceKind.Style, MapResourceKind.Source)

        /** The address each map's requests begin with, longest first. */
        private val addresses: List<Pair<String, String>> = MapStyleCatalog.all
            .mapNotNull { style -> requestAddress(style)?.let { it to style.id } }
            .sortedByDescending { it.first.length }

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
