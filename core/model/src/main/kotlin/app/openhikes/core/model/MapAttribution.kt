package app.openhikes.core.model

/**
 * What a credit's prefix says when the words are the app's own description of a layer rather than
 * a provider's wording: those are drawn in the hiker's language (`:core:ui`), while `Maps ©`,
 * `Data ©` and every name stay as they are.
 */
enum class MapCreditTopic {
    LAND_COVER,
    HIKING_ROUTES
}

/**
 * A single party credited on a map surface along with the license/project URL required by terms.
 * [prefix] is the English wording; a credit with a [topic] is drawn with that topic's words instead.
 *
 * [printedText] is the credit a picture of the map carries when it leaves the app with no link
 * beside it, such as a walk's share card: the address or wording the party's terms ask for there.
 */
data class MapAttributionCredit(
    val title: String,
    val prefix: String,
    val url: String,
    val compactTitle: String = title,
    val topic: MapCreditTopic? = null,
    val printedText: String = "$prefix $title"
) {
    val plainText: String
        get() = "$prefix $title"
}

/**
 * Ordered attribution credits required for the currently rendered map and active overlays.
 */
data class MapAttribution(val credits: List<MapAttributionCredit>) {
    val plainText: String
        get() = credits.joinToString(separator = ", ") { it.plainText }

    /** One [MapAttributionCredit.printedText] per credit, for a picture of the map. */
    val printedLines: List<String>
        get() = credits.map { it.printedText }

    val compactText: String
        get() = if (credits.isEmpty()) {
            ""
        } else {
            "© " + credits.joinToString(separator = ", ") { it.compactTitle }
        }

    /**
     * Appends credits from [previews] that are not already present (matched by license [MapAttributionCredit.url]),
     * preserving first-seen order so Map Modes credits every pictured style and sample image.
     */
    fun including(previews: List<MapAttribution>): MapAttribution {
        val seenUrls = LinkedHashSet<String>()
        val merged = ArrayList<MapAttributionCredit>()
        for (credit in credits + previews.flatMap { it.credits }) {
            if (seenUrls.add(credit.url)) {
                merged.add(credit)
            }
        }
        return MapAttribution(merged)
    }

    companion object {
        internal val openFreeMap = MapAttributionCredit(
            title = "OpenFreeMap",
            prefix = "Maps ©",
            url = "https://openfreemap.org",
            compactTitle = "OpenFreeMap"
        )

        internal val openMapTiles = MapAttributionCredit(
            title = "OpenMapTiles",
            prefix = "©",
            url = "https://www.openmaptiles.org/",
            compactTitle = "OpenMapTiles"
        )

        internal val openStreetMap = MapAttributionCredit(
            title = "OpenStreetMap contributors",
            prefix = "Data ©",
            url = "https://www.openstreetmap.org/copyright",
            compactTitle = "OpenStreetMap",
            // OpenStreetMap's attribution guidelines ask a map with no link for the copyright page's address.
            printedText = "© OpenStreetMap contributors, openstreetmap.org/copyright"
        )

        internal val esaWorldCover = MapAttributionCredit(
            title = "ESA WorldCover",
            prefix = "Land cover ©",
            url = "https://esa-worldcover.org",
            compactTitle = "ESA WorldCover",
            topic = MapCreditTopic.LAND_COVER,
            // The wording ESA WorldCover's CC BY 4.0 terms ask for.
            printedText = "© ESA WorldCover project 2020 / Contains modified Copernicus Sentinel data (2020) " +
                "processed by ESA WorldCover consortium"
        )

        internal val copernicusDem = MapAttributionCredit(
            title = ElevationCredit.SOURCE_NAME,
            prefix = "©",
            url = ElevationCredit.PRODUCT_PAGE_URL,
            compactTitle = "Copernicus"
        )

        internal val waymarkedTrails = MapAttributionCredit(
            title = "Waymarked Trails",
            prefix = "Hiking routes ©",
            url = "https://hiking.waymarkedtrails.org",
            compactTitle = "Waymarked Trails",
            topic = MapCreditTopic.HIKING_ROUTES
        )

        fun forOpenFreeMap(showsHikingRoutes: Boolean): MapAttribution = withOptionalHikingRoutes(
            base = listOf(openFreeMap, openMapTiles, openStreetMap),
            showsHikingRoutes = showsHikingRoutes
        )

        fun forOpenHikes(showsHikingRoutes: Boolean): MapAttribution = withOptionalHikingRoutes(
            base = listOf(openStreetMap, esaWorldCover),
            showsHikingRoutes = showsHikingRoutes
        )

        /** The OpenHikes map drawn off screen for a share card, widget or watch, without relief or hiking routes. */
        val forMapPictures: MapAttribution
            get() = forOpenHikes(showsHikingRoutes = false)

        fun forOpenHikesTerrain(showsHikingRoutes: Boolean): MapAttribution = withOptionalHikingRoutes(
            base = listOf(openStreetMap, esaWorldCover, copernicusDem),
            showsHikingRoutes = showsHikingRoutes
        )

        fun forOpenStreetMapRaster(showsHikingRoutes: Boolean): MapAttribution = withOptionalHikingRoutes(
            base = listOf(openStreetMap),
            showsHikingRoutes = showsHikingRoutes
        )

        fun forStyle(mapStyleId: String, showsHikingRoutes: Boolean): MapAttribution = when (mapStyleId) {
            MapStyleId.OPENHIKES_TERRAIN,
            MapStyleId.OPENHIKES_TERRAIN_DARK -> forOpenHikesTerrain(showsHikingRoutes)
            MapStyleId.OPENFREEMAP -> forOpenFreeMap(showsHikingRoutes)
            MapStyleId.OSM_RASTER -> forOpenStreetMapRaster(showsHikingRoutes)
            else -> forOpenHikes(showsHikingRoutes)
        }

        /**
         * Credits displayed along the foot of Map Modes: [selected] and its active hiking-routes layer,
         * followed by every other card pictured there (each map in [MapStyleCatalog.all]) and the two
         * Hiking Routes sample images (OpenStreetMap and Waymarked Trails style).
         */
        fun forMapModes(selected: MapStyle, showsHikingRoutes: Boolean): MapAttribution {
            val active = forStyle(selected.id, showsHikingRoutes)
            val routeSampleCredits = MapAttribution(listOf(openStreetMap, waymarkedTrails))
            val previewCredits = MapStyleCatalog.all.map { it.attribution } + routeSampleCredits
            return active.including(previewCredits)
        }

        private fun withOptionalHikingRoutes(
            base: List<MapAttributionCredit>,
            showsHikingRoutes: Boolean
        ): MapAttribution {
            val list = buildList {
                addAll(base)
                if (showsHikingRoutes) {
                    add(waymarkedTrails)
                }
            }
            return MapAttribution(list)
        }
    }
}
