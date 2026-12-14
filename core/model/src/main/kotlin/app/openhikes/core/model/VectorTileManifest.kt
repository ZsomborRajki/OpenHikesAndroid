package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * Tile server manifest (`https://tiles.openhikes.app/manifest.json`) declaring the current
 * Protomaps basemap and OpenHikes extras PMTiles archive names served by the OpenHikes tile server.
 */
@Serializable
data class VectorTileArchiveManifest(
    val version: Int,
    val revision: Int,
    val basemaps: List<BasemapArchive> = emptyList(),
    val extras: List<ExtrasArchive> = emptyList(),
    val routing: List<SquareArchive> = emptyList(),
    val places: List<SquareArchive> = emptyList(),
    val elevation: List<SquareArchive> = emptyList(),
    val trails: List<SquareArchive> = emptyList(),
    val routes: List<SquareArchive> = emptyList()
) {
    /**
     * Resolves the newest compatible basemap and optional extras source on [serverBaseUrl],
     * or `null` if [version] is unsupported or no compatible basemap archive is listed.
     */
    fun sourceOn(serverBaseUrl: String): VectorTileSource? {
        val basemap = if (version == CURRENT_VERSION) basemaps.firstOrNull { it.isDrawn } else null
        return basemap?.let { chosen ->
            val normalizedBase = serverBaseUrl.trimEnd('/')
            val drawnExtras = extras.firstOrNull { it.isDrawn }
            val activeRouting = routing.firstOrNull { it.isReadableRouting }
            val activePlaces = places.firstOrNull { it.isReadablePlaces }
            val activeElevation = elevation.firstOrNull { it.isReadableElevation }
            val activeTrails = trails.firstOrNull { it.isReadableTrails }
            val activeRoutes = routes.firstOrNull { it.isReadableRoutes }
            VectorTileSource(
                basemapArchiveName = chosen.name,
                basemapUrl = "$normalizedBase/${chosen.name}",
                maximumZoom = chosen.maximumZoom,
                extras = drawnExtras?.let { item ->
                    ExtrasTileSource(
                        archiveName = item.name,
                        archiveUrl = "$normalizedBase/${item.name}",
                        minimumZoom = item.minimumZoom
                    )
                },
                routing = activeRouting?.let { item ->
                    RoutingArchiveSource(
                        archiveName = item.name,
                        archiveUrl = "$normalizedBase/${item.name}",
                        zoom = item.zoom
                    )
                },
                places = activePlaces?.let { item ->
                    PlacesArchiveSource(
                        archiveName = item.name,
                        archiveUrl = "$normalizedBase/${item.name}",
                        zoom = item.zoom
                    )
                },
                elevation = activeElevation?.let { item ->
                    ElevationArchiveSource(
                        archiveName = item.name,
                        archiveUrl = "$normalizedBase/${item.name}",
                        zoom = item.zoom
                    )
                },
                trails = activeTrails?.let { item ->
                    TrailsArchiveSource(
                        archiveName = item.name,
                        archiveUrl = "$normalizedBase/${item.name}",
                        zoom = item.zoom
                    )
                },
                routes = activeRoutes?.let { item ->
                    RoutesArchiveSource(archiveName = item.name, archiveUrl = "$normalizedBase/${item.name}")
                }
            )
        }
    }

    @Serializable
    data class BasemapArchive(val name: String, val schema: Int, val maximumZoom: Int) {
        val isDrawn: Boolean
            get() = schema == OfflineCountryManifest.READABLE_SCHEMA &&
                isArchiveName(name) &&
                maximumZoom in VALID_ZOOM_RANGE
    }

    @Serializable
    data class ExtrasArchive(val name: String, val generation: Int, val minimumZoom: Int) {
        val isDrawn: Boolean
            get() = generation in 1..READABLE_EXTRAS_GENERATION &&
                isArchiveName(name) &&
                minimumZoom in VALID_ZOOM_RANGE
    }

    @Serializable
    data class SquareArchive(val name: String, val generation: Int, val zoom: Int) {
        val isReadableRouting: Boolean
            get() = generation == TrailGraphSquareGrid.GENERATION &&
                zoom == TrailGraphSquareGrid.REGION_ZOOM &&
                isArchiveName(name) &&
                name.startsWith(ROUTING_ARCHIVE_PREFIX)

        val isReadablePlaces: Boolean
            get() = generation == PlaceSquareGrid.GENERATION &&
                zoom == PlaceSquareGrid.ARCHIVE_ZOOM &&
                isArchiveName(name) &&
                name.startsWith(PLACES_ARCHIVE_PREFIX)

        val isReadableElevation: Boolean
            get() = generation == ElevationSquareGrid.GENERATION &&
                zoom == ElevationSquareGrid.ARCHIVE_ZOOM &&
                isArchiveName(name) &&
                name.startsWith(ELEVATION_ARCHIVE_PREFIX)

        val isReadableTrails: Boolean
            get() = generation == TrailCellGrid.GENERATION &&
                zoom == TrailCellGrid.ARCHIVE_ZOOM &&
                isArchiveName(name) &&
                name.startsWith(TRAILS_ARCHIVE_PREFIX)

        /** A `routes` archive holds four levels of hiking-routes squares, the deepest at [zoom]. */
        val isReadableRoutes: Boolean
            get() = generation == RouteSquareGrid.GENERATION &&
                zoom == RouteSquareLevel.DETAIL.archiveZoom &&
                isArchiveName(name) &&
                name.startsWith(ROUTES_ARCHIVE_PREFIX)
    }

    companion object {
        const val DEFAULT_SERVER_BASE_URL = "https://tiles.openhikes.app"
        const val CURRENT_VERSION = 1
        const val READABLE_EXTRAS_GENERATION = OfflineCountryManifest.READABLE_EXTRAS_GENERATION
        private const val ROUTING_ARCHIVE_PREFIX = "routing-"
        private const val PLACES_ARCHIVE_PREFIX = "places-"
        private const val ELEVATION_ARCHIVE_PREFIX = "elevation-"
        private const val TRAILS_ARCHIVE_PREFIX = "trails-"
        private const val ROUTES_ARCHIVE_PREFIX = "routes-"
        private const val MAX_ARCHIVE_NAME_LENGTH = 64
        private val VALID_ZOOM_RANGE = 0..30

        /**
         * Validates that [name] is a safe archive object name served by `tiles.openhikes.app`:
         * 1..64 ASCII lowercase letters, digits, and single non-edge hyphens.
         */
        fun isArchiveName(name: String): Boolean {
            if (name.length !in 1..MAX_ARCHIVE_NAME_LENGTH) return false
            val parts = name.split('-')
            return parts.all { part ->
                part.isNotEmpty() && part.all { ch -> ch in 'a'..'z' || ch in '0'..'9' }
            }
        }
    }
}

/**
 * Resolved vector tile archive endpoints for OpenHikes basemap and optional extras overlays.
 */
@Serializable
data class VectorTileSource(
    val basemapArchiveName: String,
    val basemapUrl: String,
    val maximumZoom: Int,
    val extras: ExtrasTileSource? = null,
    val routing: RoutingArchiveSource? = null,
    val places: PlacesArchiveSource? = null,
    val elevation: ElevationArchiveSource? = null,
    val trails: TrailsArchiveSource? = null,
    val routes: RoutesArchiveSource? = null
) {
    /**
     * Returns the source tile coordinate clamped to [maximumZoom] so deeper map zooms overzoom cleanly.
     */
    fun dataTileFor(address: TileAddress): TileAddress = address.overzoomedTo(maximumZoom)

    fun basemapTileUrl(address: TileAddress): String {
        val dataTile = dataTileFor(address)
        return "$basemapUrl/${dataTile.z}/${dataTile.x}/${dataTile.y}.mvt"
    }

    fun extrasTileUrl(address: TileAddress): String? {
        val activeExtras = extras
        val dataTile = dataTileFor(address)
        return if (activeExtras != null && dataTile.z >= activeExtras.minimumZoom) {
            "${activeExtras.archiveUrl}/${dataTile.z}/${dataTile.x}/${dataTile.y}.mvt"
        } else {
            null
        }
    }
}

/**
 * Resolved extras vector tile archive endpoint paired with a [VectorTileSource].
 */
@Serializable
data class ExtrasTileSource(val archiveName: String, val archiveUrl: String, val minimumZoom: Int)

/**
 * Resolved pre-built OSM routing graph archive endpoint paired with a [VectorTileSource].
 */
@Serializable
data class RoutingArchiveSource(val archiveName: String, val archiveUrl: String, val zoom: Int) {
    fun squareTileUrl(region: TrailGraphRegion): String = "$archiveUrl/${region.zoom}/${region.x}/${region.y}.bin"
}

/**
 * Resolved pre-built OSM places archive endpoint paired with a [VectorTileSource].
 */
@Serializable
data class PlacesArchiveSource(val archiveName: String, val archiveUrl: String, val zoom: Int) {
    fun squareTileUrl(square: PlaceSquare): String = "$archiveUrl/$zoom/${square.column}/${square.row}.bin"
}

/**
 * Resolved pre-built Copernicus DEM elevation archive endpoint paired with a [VectorTileSource].
 */
@Serializable
data class ElevationArchiveSource(val archiveName: String, val archiveUrl: String, val zoom: Int) {
    fun squareTileUrl(square: ElevationSquare): String = "$archiveUrl/$zoom/${square.column}/${square.row}.bin"
}

/**
 * Resolved pre-built curated OSM hiking trails archive endpoint paired with a [VectorTileSource].
 */
@Serializable
data class TrailsArchiveSource(val archiveName: String, val archiveUrl: String, val zoom: Int) {
    fun squareTileUrl(cell: TrailCell): String = "$archiveUrl/$zoom/${cell.column}/${cell.row}.bin"
}

/**
 * Resolved pre-built OSM hiking-routes archive endpoint paired with a [VectorTileSource]: each
 * [RouteSquare] is the tile at its own row and column, at its level's [RouteSquareLevel.archiveZoom].
 */
@Serializable
data class RoutesArchiveSource(val archiveName: String, val archiveUrl: String) {
    fun squareTileUrl(square: RouteSquare): String =
        "$archiveUrl/${square.level.archiveZoom}/${square.column}/${square.row}.bin"
}
