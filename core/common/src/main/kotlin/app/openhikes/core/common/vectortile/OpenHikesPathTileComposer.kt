package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress

/**
 * What kind of way a path is, as OpenStreetMap Carto files it, and the map zoom it is drawn from.
 * A footway and a plain path are drawn alike.
 */
enum class OpenHikesPathKind(val key: String, val firstZoom: Int) {
    FOOTWAY("footway", firstZoom = 14),
    CYCLEWAY("cycleway", firstZoom = 13),
    BRIDLEWAY("bridleway", firstZoom = 13),
    TRACK("track", firstZoom = 13),
    STEPS("steps", firstZoom = 14);

    companion object {
        fun of(key: String?): OpenHikesPathKind? = entries.firstOrNull { it.key == key }
    }
}

/** A way's surface, as the extras say it; `null` in [OpenHikesPathTraits] where nobody mapped one. */
enum class OpenHikesPathSurface(val key: String) {
    PAVED("paved"),
    UNPAVED("unpaved");

    companion object {
        fun of(key: String?): OpenHikesPathSurface? = entries.firstOrNull { it.key == key }
    }
}

/** Where a way runs: on the ground, over a bridge, or through a tunnel. */
enum class OpenHikesPathLevel(val key: String) {
    GROUND("ground"),
    BRIDGE("bridge"),
    TUNNEL("tunnel")
}

/**
 * The line a path is drawn with, so that a hiker tells them apart by the pattern and not by color
 * alone: a track's grade by how broken its line is, from [SOLID] for the firmest to [DOTS] for the
 * softest, a footway's surface by its dashes, and a flight of steps by its rungs. Each is one line
 * layer, so the map draws a handful of patterns rather than one per way.
 */
enum class OpenHikesPathDash(val key: String) {
    /** A track of grade 1, the firmest. */
    SOLID("solid"),

    /** A track of grade 2. */
    LONG_DASH("long_dash"),

    /** A track of grade 3, and a bridleway. */
    DASH("dash"),

    /** A track of grade 4. */
    SHORT_DASH("short_dash"),

    /** A track of grade 5, and an unpaved footway or cycleway. */
    DOTS("dots"),

    /** A track of no grade mapped. */
    DASH_DOT("dash_dot"),

    /** A paved footway or cycleway. */
    FINE_DASH("fine_dash"),

    /** A footway or cycleway of no surface mapped: neither paved nor unpaved. */
    DOT_DASH("dot_dash"),

    /** A flight of steps. */
    STEPS("steps")
}

/**
 * One path as its tile describes it. [grade] is a track's grade, 1 for the firmest to 5, or `null`
 * where none is mapped; [surface] is `null` where none is mapped. [isClosed] is `true` only where
 * the data says the way is closed to those it is for: a way with no `access` is never closed.
 */
data class OpenHikesPathTraits(
    val kind: OpenHikesPathKind,
    val surface: OpenHikesPathSurface? = null,
    val grade: Int? = null,
    val isClosed: Boolean = false,
    val level: OpenHikesPathLevel = OpenHikesPathLevel.GROUND
) {
    /** How the path is drawn. */
    val dash: OpenHikesPathDash
        get() = when (kind) {
            OpenHikesPathKind.STEPS -> OpenHikesPathDash.STEPS
            OpenHikesPathKind.BRIDLEWAY -> OpenHikesPathDash.DASH
            OpenHikesPathKind.TRACK -> when (grade) {
                FIRMEST_GRADE -> OpenHikesPathDash.SOLID
                FIRM_GRADE -> OpenHikesPathDash.LONG_DASH
                MIXED_GRADE -> OpenHikesPathDash.DASH
                SOFT_GRADE -> OpenHikesPathDash.SHORT_DASH
                SOFTEST_GRADE -> OpenHikesPathDash.DOTS
                else -> OpenHikesPathDash.DASH_DOT
            }
            OpenHikesPathKind.FOOTWAY, OpenHikesPathKind.CYCLEWAY -> when (surface) {
                OpenHikesPathSurface.PAVED -> OpenHikesPathDash.FINE_DASH
                OpenHikesPathSurface.UNPAVED -> OpenHikesPathDash.DOTS
                null -> OpenHikesPathDash.DOT_DASH
            }
        }

    /**
     * The map zoom the path is drawn from: its kind's, and for a closed one
     * [OpenHikesPathTileComposer.CLOSED_FIRST_ZOOM], as Carto holds closed ways back so the open
     * ones read first.
     */
    val firstZoom: Int
        get() = if (isClosed) maxOf(kind.firstZoom, OpenHikesPathTileComposer.CLOSED_FIRST_ZOOM) else kind.firstZoom

    private companion object {
        const val FIRMEST_GRADE = 1
        const val FIRM_GRADE = 2
        const val MIXED_GRADE = 3
        const val SOFT_GRADE = 4
        const val SOFTEST_GRADE = 5
    }
}

/**
 * Builds the OpenHikes map's one `paths` layer per tile, and the [OpenHikesCliffLines] beside it,
 * the way iOS's `VectorTilePainter+Roads` chooses its paths: from the hiking extras' `paths` layer
 * where the tile has extras, and from the basemap's `roads` of kind `path` where it does not. The
 * basemap merges a path's ways into one line and keeps none of a track's grade or a path's
 * surface, and its `access` only at zoom 15, so the extras are the better source wherever they
 * arrived; drawing only one of the two keeps a path from being painted twice. An extras tile with
 * no `paths` layer has no path for the basemap to stand in for: the extras hold every path from
 * the zoom the map first draws one.
 *
 * The cliffs follow the same rule: the extras' where the tile has extras, with their direction, and
 * the basemap's plain `earth` cliffs only where it does not, so a drop is never drawn twice.
 *
 * Each output path carries its [OpenHikesPathKind] key ([PROP_KIND]), its [OpenHikesPathDash] key
 * ([PROP_DASH]), whether it is closed ([PROP_CLOSED]), its [OpenHikesPathLevel] key ([PROP_LEVEL])
 * and the zoom it is drawn from ([PROP_MIN_ZOOM]). The work is linear in the tile: features are
 * copied, never cut or joined.
 */
object OpenHikesPathTileComposer {
    const val OUTPUT_PATHS = "paths"

    const val PROP_KIND = "kind"
    const val PROP_DASH = "dash"
    const val PROP_CLOSED = "closed"
    const val PROP_LEVEL = "level"
    const val PROP_MIN_ZOOM = "min_zoom"

    /** Carto draws a closed path from this zoom, and an open one from its kind's first zoom. */
    const val CLOSED_FIRST_ZOOM = 15

    private const val LAYER_EXTRAS_PATHS = "paths"
    private const val LAYER_ROADS = "roads"
    private const val KEY_KIND = "kind"
    private const val KEY_KIND_DETAIL = "kind_detail"
    private const val KEY_SURFACE = "surface"
    private const val KEY_TRACKTYPE = "tracktype"
    private const val KEY_ACCESS = "access"
    private const val KEY_MIN_ZOOM = "min_zoom"
    private const val BASEMAP_PATH_KIND = "path"
    private const val GRADE_PREFIX = "grade"
    private val GRADES = 1..5

    /** The only `access` the extras keep: closed to those the way is for, as Carto reads it. */
    private const val EXTRAS_CLOSED_ACCESS = "no"

    /**
     * The basemap's `access` values that close a way to the public, as Carto reads them
     * (`carto_int_access`). `permissive`, `yes`, `destination` and `customers` leave it open.
     */
    val CLOSING_ACCESS: Set<String> = setOf(
        "no",
        "private",
        "permit",
        "agricultural",
        "forestry",
        "agricultural;forestry"
    )

    /**
     * The basemap's `path` details that are no path: a pedestrian street and a pier are drawn with
     * the roads, and Carto draws no platform or corridor.
     */
    val BASEMAP_NOT_PATHS: Set<String> = setOf("pedestrian", "pier", "platform", "corridor")

    private val EXTRAS_KEYS = setOf(KEY_KIND, KEY_SURFACE, KEY_TRACKTYPE, KEY_ACCESS, BRIDGE_KEY, TUNNEL_KEY) +
        OpenHikesCliffLines.EXTRAS_KEYS
    private val BASEMAP_KEYS = setOf(KEY_KIND, KEY_KIND_DETAIL, KEY_ACCESS, BRIDGE_KEY, TUNNEL_KEY, KEY_MIN_ZOOM) +
        OpenHikesCliffLines.BASEMAP_KEYS
    private val BASEMAP_LAYERS = setOf(LAYER_ROADS, OpenHikesCliffLines.LAYER_EARTH)

    /**
     * The tile's paths and cliffs from its extras, or `null` where the extras did not arrive (`null`, empty or
     * unreadable bytes), so the caller can fall back to [composeFromBasemap]. [extrasTile] and
     * [targetTile] are given when the extras tile is a parent of the tile being drawn.
     */
    fun composeFromExtras(
        extrasBytes: ByteArray?,
        extrasTile: TileAddress? = null,
        targetTile: TileAddress? = null
    ): ByteArray? {
        val extras = decodeExtras(extrasBytes) ?: return null
        val projection = if (extrasTile != null && targetTile != null && extrasTile != targetTile) {
            extrasTile to targetTile
        } else {
            null
        }
        val paths = extras.layers[LAYER_EXTRAS_PATHS]?.let { extrasPaths(it, projection) }
        val cliffs = extras.layers[OpenHikesCliffLines.LAYER_EXTRAS_CLIFFS]?.let {
            val extent = if (projection != null) MapboxVectorTile.DEFAULT_EXTENT else it.extent
            MvtLayer(OpenHikesCliffLines.OUTPUT_CLIFFS, extent, OpenHikesCliffLines.fromExtras(it, projection, extent))
        }
        return encode(paths, cliffs)
    }

    /**
     * The tile's paths from the basemap's `roads`, and its plain cliffs, for a tile whose extras did
     * not arrive.
     */
    fun composeFromBasemap(basemapBytes: ByteArray): ByteArray {
        val layers = decodeBasemap(basemapBytes) ?: return ByteArray(0)
        val paths = layers[LAYER_ROADS]?.let {
            MvtLayer(OUTPUT_PATHS, it.extent, it.features.mapNotNull(::basemapPathFeature))
        }
        val cliffs = layers[OpenHikesCliffLines.LAYER_EARTH]?.let {
            MvtLayer(OpenHikesCliffLines.OUTPUT_CLIFFS, it.extent, OpenHikesCliffLines.fromBasemap(it))
        }
        return encode(paths, cliffs)
    }

    private fun decodeExtras(bytes: ByteArray?): MapboxVectorTile? = bytes?.takeIf { it.isNotEmpty() }
        ?.let { runCatching { MapboxVectorTile.decode(bytes = it, layerNames = null, propertyKeys = EXTRAS_KEYS) } }
        ?.getOrNull()
        ?.takeIf { it.layers.isNotEmpty() }

    private fun decodeBasemap(bytes: ByteArray): Map<String, MvtLayer>? = bytes.takeIf { it.isNotEmpty() }
        ?.let { runCatching { MapboxVectorTile.decode(it, BASEMAP_LAYERS, BASEMAP_KEYS) } }
        ?.getOrNull()
        ?.layers

    private fun extrasPaths(layer: MvtLayer, projection: Pair<TileAddress, TileAddress>?): MvtLayer {
        val extent = if (projection != null) MapboxVectorTile.DEFAULT_EXTENT else layer.extent
        val features = layer.features.mapNotNull { feature ->
            val traits = if (feature.type == MvtGeometryType.LINE_STRING) {
                extrasTraits(
                    kind = feature.string(KEY_KIND),
                    surface = feature.string(KEY_SURFACE),
                    tracktype = feature.string(KEY_TRACKTYPE),
                    access = feature.string(KEY_ACCESS),
                    level = feature.level()
                )
            } else {
                null
            }
            val geometry = traits?.let {
                projection?.let { (parent, target) ->
                    MvtGeometryCodec.encodeLines(
                        MvtGeometryCodec.decodeLines(feature.geometry).map {
                            MvtGeometryCodec.projectFromParent(it, parent, target, layer.extent, extent)
                        }
                    )
                } ?: feature.geometry
            }
            if (traits != null && geometry != null && geometry.isNotEmpty()) {
                pathFeature(traits, traits.firstZoom, geometry)
            } else {
                null
            }
        }
        return MvtLayer(OUTPUT_PATHS, extent, features)
    }

    private fun basemapPathFeature(feature: MvtFeature): MvtFeature? {
        val isPath = feature.type == MvtGeometryType.LINE_STRING && feature.string(KEY_KIND) == BASEMAP_PATH_KIND
        val traits = if (isPath) {
            basemapTraits(
                detail = feature.string(KEY_KIND_DETAIL),
                access = feature.string(KEY_ACCESS),
                level = feature.level()
            )
        } else {
            null
        }
        return traits?.let {
            pathFeature(it, maxOf(it.firstZoom, feature.integerValue(KEY_MIN_ZOOM) ?: 0), feature.geometry)
        }
    }

    /**
     * What the extras say of one of their paths, or `null` for a kind this build does not know.
     * Only the extras' `no` closes it: they keep no other `access`.
     */
    fun extrasTraits(
        kind: String?,
        surface: String?,
        tracktype: String?,
        access: String?,
        level: OpenHikesPathLevel = OpenHikesPathLevel.GROUND
    ): OpenHikesPathTraits? {
        val filed = OpenHikesPathKind.of(kind) ?: return null
        return OpenHikesPathTraits(
            kind = filed,
            surface = OpenHikesPathSurface.of(surface),
            grade = trackGrade(tracktype),
            isClosed = access == EXTRAS_CLOSED_ACCESS,
            level = level
        )
    }

    /**
     * What the basemap can say of one of its `path` roads: the kind its `kind_detail` names (a
     * plain path, a sidewalk or a crossing is a footway) and whether its `access` closes it, or
     * `null` for what is no path ([BASEMAP_NOT_PATHS]).
     */
    fun basemapTraits(
        detail: String?,
        access: String?,
        level: OpenHikesPathLevel = OpenHikesPathLevel.GROUND
    ): OpenHikesPathTraits? {
        if (detail == null || detail in BASEMAP_NOT_PATHS) return null
        return OpenHikesPathTraits(
            kind = OpenHikesPathKind.of(detail) ?: OpenHikesPathKind.FOOTWAY,
            isClosed = access != null && access in CLOSING_ACCESS,
            level = level
        )
    }

    /** A track's grade out of its `tracktype`, `grade1` to `grade5`. */
    fun trackGrade(tracktype: String?): Int? {
        if (tracktype == null || !tracktype.startsWith(GRADE_PREFIX)) return null
        return tracktype.removePrefix(GRADE_PREFIX).toIntOrNull()?.takeIf { it in GRADES }
    }
}

private fun MvtFeature.level(): OpenHikesPathLevel = when {
    boolean(TUNNEL_KEY) -> OpenHikesPathLevel.TUNNEL
    boolean(BRIDGE_KEY) -> OpenHikesPathLevel.BRIDGE
    else -> OpenHikesPathLevel.GROUND
}

private fun pathFeature(traits: OpenHikesPathTraits, minZoom: Int, geometry: IntArray): MvtFeature = MvtFeature(
    type = MvtGeometryType.LINE_STRING,
    properties = mapOf(
        OpenHikesPathTileComposer.PROP_KIND to MvtValue.Text(traits.kind.key),
        OpenHikesPathTileComposer.PROP_DASH to MvtValue.Text(traits.dash.key),
        OpenHikesPathTileComposer.PROP_CLOSED to MvtValue.Bool(traits.isClosed),
        OpenHikesPathTileComposer.PROP_LEVEL to MvtValue.Text(traits.level.key),
        OpenHikesPathTileComposer.PROP_MIN_ZOOM to MvtValue.IntNum(minZoom.toLong())
    ),
    geometry = geometry
)

/** The tile's non-empty layers, or no bytes at all where it has none. */
private fun encode(vararg layers: MvtLayer?): ByteArray {
    val drawn = layers.filterNotNull().filter { it.features.isNotEmpty() }
    if (drawn.isEmpty()) return ByteArray(0)
    return MapboxVectorTile.encode(MapboxVectorTile(drawn.associateBy { it.name }))
}

private const val BRIDGE_KEY = "is_bridge"
private const val TUNNEL_KEY = "is_tunnel"
