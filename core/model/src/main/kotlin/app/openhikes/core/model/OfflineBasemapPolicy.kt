package app.openhikes.core.model

/**
 * What the hiker's downloaded maps can do for the part of the world the map is looking at.
 */
enum class DownloadedBasemapCoverage {
    /** No downloaded map that can be drawn, and the list of downloads was read. */
    NONE,

    /** A downloaded map can be drawn, but not where the map is centered. */
    ELSEWHERE,

    /** A downloaded map can be drawn where the map is centered. */
    IN_VIEW,

    /**
     * The list of downloaded maps exists but could not be read, so none of them can be drawn until
     * it is read again. Only a hiker who downloaded maps has that list.
     */
    UNREADABLE
}

/**
 * A notice the map shows about its basemap. At most one shows at a time.
 */
sealed interface MapBasemapNotice {
    /**
     * The chosen style needs a connection it does not have and was never drawn this session, while
     * a downloaded map covers the view: offers to show the downloaded map instead.
     */
    data class OfferDownloadedMap(val chosenStyleId: String) : MapBasemapNotice

    /**
     * The map needs the downloaded maps to draw, but their list could not be read. Points to Offline
     * Maps, which explains it and can read the list again.
     */
    data object DownloadsUnreadable : MapBasemapNotice

    /**
     * The map drawn, [styleId], cannot load because the server it comes from refuses its tiles (see
     * [RefusedMapPolicy]). Points to Map Modes, where the hiker can pick another map; nothing
     * switches by itself.
     */
    data class TilesRefused(val styleId: String) : MapBasemapNotice
}

/**
 * What the hiker said about the basemap during this run of the app. Nothing here is saved: a new
 * launch starts over, and the hiker's chosen style is never rewritten.
 *
 * [loadedRemoteStyleIds] are the online styles drawn while online this session. MapLibre keeps
 * what they showed, so they stay usable offline ("warm") where a style never drawn shows nothing
 * ("cold").
 *
 * [keptStyleIds] are the online styles with tiles *Auto-Save Tiles* kept on this device. Those
 * draw offline from any launch, but only where they were kept: whether that is under the camera is
 * asked of [OfflineBasemapPolicy.isColdMiss] apart. They are read from the device, not said by the
 * hiker, but like the rest they only decide what draws now.
 */
data class MapBasemapSession(
    val loadedRemoteStyleIds: Set<String> = emptySet(),
    val keptStyleIds: Set<String> = emptySet(),
    val downloadedMapStyleIds: Set<String> = emptySet(),
    val dismissedNotices: Set<MapBasemapNotice> = emptySet()
)

/**
 * The style the map draws and the notice it shows, if any. [displayedStyleId] differs from
 * [chosenStyleId] only while the downloaded map stands in for a style that cannot draw.
 */
data class MapBasemapDecision(
    val chosenStyleId: String,
    val displayedStyleId: String = chosenStyleId,
    val notice: MapBasemapNotice? = null
) {
    val showsDownloadedMapInstead: Boolean
        get() = displayedStyleId != chosenStyleId
}

/**
 * Decides which style the map draws when the chosen one needs a connection that is not there.
 *
 * The hiker's chosen style always wins whenever it can draw: online, or offline after it was drawn
 * this session. Only when it cannot (a cold miss) is anything offered, and only if a downloaded
 * map covers the view. Once the hiker takes the offer for a style, the downloaded map stands in for
 * that style whenever it cannot draw, without asking again, until the app is closed; the moment it
 * can draw again (a connection comes back, Data Saver is turned off) it is drawn again by itself.
 */
object OfflineBasemapPolicy {
    /** The style that draws the downloaded maps when it stands in for another. */
    const val DOWNLOADED_MAP_STYLE_ID = MapStyleId.OPENHIKES

    /** Whether [style] draws only with a connection: every style but OpenHikes's own. */
    fun needsConnection(style: MapStyle): Boolean = style.kind != MapStyleKind.OPENHIKES_VECTOR

    /**
     * Whether [style] cannot draw now: it needs a connection, has none, was never drawn this
     * session, and has no tiles kept where the camera is ([keptTilesInView]). Tiles kept elsewhere
     * do not draw this view, so they leave it as cold as no tiles at all.
     */
    fun isColdMiss(
        style: MapStyle,
        allowsRemoteRequests: Boolean,
        session: MapBasemapSession,
        keptTilesInView: Boolean = false
    ): Boolean = needsConnection(style) &&
        !allowsRemoteRequests &&
        style.id !in session.loadedRemoteStyleIds &&
        !(keptTilesInView && style.id in session.keptStyleIds)

    fun decide(
        chosenStyle: MapStyle,
        allowsRemoteRequests: Boolean,
        coverage: DownloadedBasemapCoverage,
        session: MapBasemapSession,
        keptTilesInView: Boolean = false
    ): MapBasemapDecision {
        val chosenStyleId = chosenStyle.id
        val needsDownloads = if (needsConnection(chosenStyle)) {
            isColdMiss(chosenStyle, allowsRemoteRequests, session, keptTilesInView)
        } else {
            !allowsRemoteRequests
        }
        if (!needsDownloads) return MapBasemapDecision(chosenStyleId = chosenStyleId)

        val tookOffer = chosenStyleId in session.downloadedMapStyleIds
        val notice: MapBasemapNotice? = when {
            coverage == DownloadedBasemapCoverage.UNREADABLE -> MapBasemapNotice.DownloadsUnreadable
            !needsConnection(chosenStyle) || tookOffer -> null
            coverage == DownloadedBasemapCoverage.IN_VIEW -> MapBasemapNotice.OfferDownloadedMap(chosenStyleId)
            else -> null
        }
        // Once taken, the offer holds while any downloaded map can draw, so panning across a
        // border does not swap the whole map back and forth.
        val standsIn = needsConnection(chosenStyle) &&
            tookOffer &&
            (coverage == DownloadedBasemapCoverage.IN_VIEW || coverage == DownloadedBasemapCoverage.ELSEWHERE)
        return MapBasemapDecision(
            chosenStyleId = chosenStyleId,
            displayedStyleId = if (standsIn) DOWNLOADED_MAP_STYLE_ID else chosenStyleId,
            notice = notice?.takeUnless { it in session.dismissedNotices }
        )
    }

    /**
     * How the downloaded maps in [state] cover [center]. A country covers it when its outline
     * contains it (or its bounds, for a country listed without an outline) and its basemap opens.
     */
    fun coverage(state: OfflineCountriesState, center: GeoCoordinate): DownloadedBasemapCoverage {
        if (state.holdings == OfflineHoldingsState.UNREADABLE) return DownloadedBasemapCoverage.UNREADABLE
        val drawn = state.installed.values.map { it.country }.filter { state.isDrawn(it.id) }
        return when {
            drawn.isEmpty() -> DownloadedBasemapCoverage.NONE
            drawn.any { it.covers(center) } -> DownloadedBasemapCoverage.IN_VIEW
            else -> DownloadedBasemapCoverage.ELSEWHERE
        }
    }

    private fun OfflineCountry.covers(center: GeoCoordinate): Boolean = if (outline.isEmpty()) {
        bounds.contains(longitude = center.longitude, latitude = center.latitude)
    } else {
        contains(longitude = center.longitude, latitude = center.latitude)
    }
}

/**
 * Tells the hiker when the map drawn cannot load because the server it comes from refuses its
 * tiles. Which maps are refused is heard from the map's own requests (`MapTileRefusalWatch` in
 * `:core:map` says what counts, and when it ends); this only decides whether the notice shows.
 *
 * - It is about the map drawn ([MapBasemapDecision.displayedStyleId]), never a stored choice that
 *   is not on screen: while the downloaded map stands in, or a locked Pro choice draws the free
 *   map, the map drawn is not the refused one, and nothing is said.
 * - One notice at a time: the offline notices go first, since without a connection nothing is
 *   asked and they offer something that draws.
 * - Closing it is its consumed callback: the notice for that map does not show again this session,
 *   whatever its tiles do afterwards. Until closed it stays while the refusal lasts, and goes by
 *   itself when the map's tiles come through or another map is drawn. Whether it may come back is
 *   the watch's to say: a map is told of once each time it is put on screen.
 *
 * Nothing here changes what is drawn or the hiker's stored choice: the notice offers a switch,
 * and the hiker makes it.
 */
object RefusedMapPolicy {
    fun decide(
        decision: MapBasemapDecision,
        refusedStyleIds: Set<String>,
        session: MapBasemapSession
    ): MapBasemapDecision {
        val notice = MapBasemapNotice.TilesRefused(decision.displayedStyleId)
        val tells = decision.notice == null &&
            decision.displayedStyleId in refusedStyleIds &&
            notice !in session.dismissedNotices
        return if (tells) decision.copy(notice = notice) else decision
    }
}
