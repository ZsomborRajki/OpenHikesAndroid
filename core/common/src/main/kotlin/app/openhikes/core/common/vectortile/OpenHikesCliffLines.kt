package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress

/**
 * A drop the map draws with teeth, as OpenStreetMap Carto does, and the zoom it is drawn from: a
 * cliff from zoom 13 and an embankment from zoom 15.
 */
enum class OpenHikesCliffKind(val key: String, val firstZoom: Int) {
    CLIFF("cliff", firstZoom = 13),
    EMBANKMENT("embankment", firstZoom = 15);

    companion object {
        /** An embankment by its name, and anything else the extras file as a drop a cliff, as iOS reads them. */
        fun of(key: String?): OpenHikesCliffKind = if (key == EMBANKMENT.key) EMBANKMENT else CLIFF
    }
}

/**
 * The OpenHikes map's `cliffs` lines, composed into the same tile as its paths
 * ([OpenHikesPathTileComposer]) so a drop is drawn once and costs no tile of its own.
 *
 * OpenStreetMap maps a cliff or an embankment so that the lower ground lies on the right of the
 * way's direction. The extras' `cliffs` layer keeps every way in its mapped direction, cut at the
 * tile's edge but never turned, so its lines are [PROP_ORIENTED] and their teeth can go down the
 * side that falls away. The basemap's `earth` lines of kind `cliff` stand in only on a tile whose
 * extras did not arrive. They keep no embankment, and the basemap promises nothing of their
 * direction, so they are drawn without teeth.
 *
 * Every line is copied as its tile holds it: its points keep their order, so the side the teeth
 * stand on never depends on where a tile was cut. The work is linear in the tile.
 */
object OpenHikesCliffLines {
    const val OUTPUT_CLIFFS = "cliffs"

    const val PROP_KIND = "kind"
    const val PROP_ORIENTED = "oriented"
    const val PROP_MIN_ZOOM = "min_zoom"

    internal const val LAYER_EXTRAS_CLIFFS = "cliffs"
    internal const val LAYER_EARTH = "earth"
    private const val KEY_KIND = "kind"
    private const val KEY_MIN_ZOOM = "min_zoom"

    /** The extras' cliffs and embankments, with their direction, projected into [targetTile] from a parent. */
    internal fun fromExtras(layer: MvtLayer, projection: Pair<TileAddress, TileAddress>?, extent: Int): List<MvtFeature> =
        layer.features.mapNotNull { feature ->
            if (feature.type != MvtGeometryType.LINE_STRING) return@mapNotNull null
            val kind = OpenHikesCliffKind.of(feature.string(KEY_KIND))
            val geometry = projection?.let { (parent, target) ->
                MvtGeometryCodec.encodeLines(
                    MvtGeometryCodec.decodeLines(feature.geometry).map {
                        MvtGeometryCodec.projectFromParent(it, parent, target, layer.extent, extent)
                    }
                )
            } ?: feature.geometry
            geometry.takeIf { it.isNotEmpty() }?.let { cliffFeature(kind, oriented = true, kind.firstZoom, it) }
        }

    /** The basemap's cliffs, for a tile whose extras did not arrive: drawn without teeth. */
    internal fun fromBasemap(layer: MvtLayer): List<MvtFeature> = layer.features.mapNotNull { feature ->
        val isCliff = feature.type == MvtGeometryType.LINE_STRING &&
            feature.string(KEY_KIND) == OpenHikesCliffKind.CLIFF.key
        if (!isCliff) return@mapNotNull null
        val minZoom = maxOf(OpenHikesCliffKind.CLIFF.firstZoom, feature.integerValue(KEY_MIN_ZOOM) ?: 0)
        cliffFeature(OpenHikesCliffKind.CLIFF, oriented = false, minZoom, feature.geometry)
    }

    internal val EXTRAS_KEYS: Set<String> = setOf(KEY_KIND)
    internal val BASEMAP_KEYS: Set<String> = setOf(KEY_KIND, KEY_MIN_ZOOM)
}

private fun cliffFeature(kind: OpenHikesCliffKind, oriented: Boolean, minZoom: Int, geometry: IntArray) = MvtFeature(
    type = MvtGeometryType.LINE_STRING,
    properties = mapOf(
        OpenHikesCliffLines.PROP_KIND to MvtValue.Text(kind.key),
        OpenHikesCliffLines.PROP_ORIENTED to MvtValue.Bool(oriented),
        OpenHikesCliffLines.PROP_MIN_ZOOM to MvtValue.IntNum(minZoom.toLong())
    ),
    geometry = geometry
)

internal fun MvtFeature.integerValue(key: String): Int? = when (val value = properties[key]) {
    is MvtValue.IntNum -> value.value.toInt()
    is MvtValue.UintNum -> value.value.toInt()
    is MvtValue.SintNum -> value.value.toInt()
    is MvtValue.DoubleNum -> value.value.toInt()
    is MvtValue.FloatNum -> value.value.toInt()
    else -> null
}
