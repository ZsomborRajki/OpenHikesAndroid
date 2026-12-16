package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress

/**
 * Combines Protomaps basemap `water` geometries with optional OpenHikes extras (`intermittent`,
 * `culverts`) into clean MapLibre-ready layers (`water_areas`, `water_intermittent_areas`,
 * `water_lines`) without erasing unaffected waterways or losing base water when extras are missing.
 *
 * Telling seasonal and culverted stretches apart costs the product of the two tiles' vertices, so it
 * runs under a [VectorTileWorkBudget] of [DEFAULT_WORK_BUDGET] steps. A tile that runs out of steps,
 * or whose extras cannot be used for any other reason, gets the basemap's water as it is.
 */
object OpenHikesWaterTileComposer {
    const val LAYER_WATER = "water"
    const val LAYER_INTERMITTENT = "intermittent"
    const val LAYER_CULVERTS = "culverts"

    const val OUTPUT_WATER_AREAS = "water_areas"
    const val OUTPUT_INTERMITTENT_AREAS = "water_intermittent_areas"
    const val OUTPUT_WATER_LINES = "water_lines"

    const val PROP_KIND = "kind"
    const val PROP_KIND_DETAIL = "kind_detail"
    const val PROP_INTERMITTENT = "intermittent"
    const val PROP_CULVERT = "culvert"

    val WATERWAY_KINDS: Set<String> = setOf("river", "canal", "stream", "ditch", "drain")

    private const val STYLE_TILE_PX = 256.0
    private const val EDGE_TOLERANCE_STYLE_PX = 1.0
    private const val HALF = 0.5

    /**
     * Steps one tile may take: about a tenth of a second on a desktop JVM, measured with a
     * 2,000-vertex lake under a 2,000-vertex seasonal shore, far more than real tiles need.
     */
    const val DEFAULT_WORK_BUDGET = 16_000_000L

    @Suppress("LongParameterList")
    fun compose(
        tileZoom: Int,
        basemapBytes: ByteArray,
        extrasBytes: ByteArray?,
        extrasTile: TileAddress? = null,
        targetTile: TileAddress? = null,
        workBudget: Long = DEFAULT_WORK_BUDGET
    ): ByteArray {
        val waterLayer = decodeWaterLayer(basemapBytes)
        if (waterLayer == null || waterLayer.features.isEmpty()) return ByteArray(0)

        val extras = decodeExtrasLayers(extrasBytes)
        val intermittentLayer = extras?.layers?.get(LAYER_INTERMITTENT)
        val culvertsLayer = extras?.layers?.get(LAYER_CULVERTS)
        val composed = if (intermittentLayer == null && culvertsLayer == null) {
            null
        } else {
            val context = TileProjectionContext(
                tileZoom = tileZoom,
                targetExtent = waterLayer.extent,
                extrasTile = extrasTile,
                targetTile = targetTile,
                budget = VectorTileWorkBudget(workBudget)
            )
            // Out of steps, or extras geometry the matcher cannot use: the basemap's water as it is.
            runCatching {
                ComposedWater(
                    areas = composeAreaFeatures(waterLayer, intermittentLayer, context),
                    intermittentAreas = buildIntermittentAreaFeatures(intermittentLayer, context),
                    lines = composeLineFeatures(waterLayer, intermittentLayer, culvertsLayer, context)
                )
            }.getOrNull()
        }
        val water = composed ?: ComposedWater.base(waterLayer)
        return water.encode(waterLayer.extent)
    }

    private fun decodeWaterLayer(basemapBytes: ByteArray): MvtLayer? {
        if (basemapBytes.isEmpty()) return null
        return runCatching {
            MapboxVectorTile.decode(
                bytes = basemapBytes,
                layerNames = setOf(LAYER_WATER),
                propertyKeys = setOf(PROP_KIND, PROP_KIND_DETAIL)
            ).layers[LAYER_WATER]
        }.getOrNull()
    }

    private fun decodeExtrasLayers(extrasBytes: ByteArray?): MapboxVectorTile? {
        val bytes = extrasBytes?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            MapboxVectorTile.decode(
                bytes = bytes,
                layerNames = setOf(LAYER_INTERMITTENT, LAYER_CULVERTS),
                propertyKeys = setOf(PROP_KIND, PROP_KIND_DETAIL)
            )
        }.getOrNull()
    }

    private fun composeAreaFeatures(
        waterLayer: MvtLayer,
        intermittentLayer: MvtLayer?,
        context: TileProjectionContext
    ): List<MvtFeature> {
        val dryPolygons = intermittentLayer?.let { extractPolygons(it, context) }.orEmpty()
        val out = ArrayList<MvtFeature>()
        for (feature in waterLayer.features.filter { it.type == MvtGeometryType.POLYGON }) {
            if (dryPolygons.isEmpty()) {
                out.add(feature)
            } else {
                val remaining = PolygonDifference.subtract(
                    subjects = MvtGeometryCodec.decodePolygons(feature.geometry),
                    clips = dryPolygons,
                    edgeTolerance = EDGE_TOLERANCE_STYLE_PX * context.scale,
                    budget = context.budget
                )
                val encoded = if (remaining.isEmpty()) IntArray(0) else MvtGeometryCodec.encodePolygons(remaining)
                if (encoded.isNotEmpty()) {
                    out.add(MvtFeature(MvtGeometryType.POLYGON, feature.properties, encoded, feature.id))
                }
            }
        }
        return out
    }

    private fun buildIntermittentAreaFeatures(
        intermittentLayer: MvtLayer?,
        context: TileProjectionContext
    ): List<MvtFeature> {
        val polygons = intermittentLayer?.let { extractPolygons(it, context) }.orEmpty()
        val encoded = if (polygons.isNotEmpty()) MvtGeometryCodec.encodePolygons(polygons) else IntArray(0)
        return if (encoded.isEmpty()) {
            emptyList()
        } else {
            listOf(
                MvtFeature(
                    type = MvtGeometryType.POLYGON,
                    properties = mapOf(PROP_KIND to MvtValue.Text(LAYER_WATER)),
                    geometry = encoded
                )
            )
        }
    }

    private fun composeLineFeatures(
        waterLayer: MvtLayer,
        intermittentLayer: MvtLayer?,
        culvertsLayer: MvtLayer?,
        context: TileProjectionContext
    ): List<MvtFeature> {
        val pieceScale = context.scale
        val seasonalMatcher = buildMatcher(
            layer = intermittentLayer,
            context = context,
            pieceLength = WaterwayDimensions.intermittentPiecePx(context.tileZoom) * pieceScale,
            bandWidthPx = { kind -> WaterwayDimensions.intermittentBandPx(kind, context.tileZoom) }
        )
        val culvertMatcher = buildMatcher(
            layer = culvertsLayer,
            context = context,
            pieceLength = WaterwayDimensions.CULVERT_PIECE_PX * pieceScale,
            bandWidthPx = { kind -> WaterwayDimensions.culvertBandPx(kind, context.tileZoom) }
        )

        val out = ArrayList<MvtFeature>()
        for (feature in waterLayer.features) {
            val kind = if (feature.type == MvtGeometryType.LINE_STRING) resolveWaterwayKind(feature) else null
            val parts = if (kind != null) MvtGeometryCodec.decodeLines(feature.geometry) else emptyList()
            if (kind != null && parts.isNotEmpty()) {
                emitSplitLine(out, kind, parts, seasonalMatcher, culvertMatcher)
            }
        }
        return out
    }

    private fun emitSplitLine(
        out: MutableList<MvtFeature>,
        kind: String,
        parts: List<List<MvtPoint>>,
        seasonalMatcher: WaterwayStretches?,
        culvertMatcher: WaterwayStretches?
    ) {
        var open = parts
        culvertMatcher?.split(open)?.let { split ->
            emitLineParts(out, kind, split.along, intermittent = false, culvert = true)
            open = split.rest
        }
        if (open.isEmpty()) return

        val seasonalSplit = seasonalMatcher?.split(open)
        if (seasonalSplit == null) {
            emitLineParts(out, kind, open, intermittent = false, culvert = false)
        } else {
            emitLineParts(out, kind, seasonalSplit.along, intermittent = true, culvert = false)
            if (seasonalSplit.rest.isNotEmpty()) {
                emitLineParts(out, kind, seasonalSplit.rest, intermittent = false, culvert = false)
            }
        }
    }

    private fun emitLineParts(
        out: MutableList<MvtFeature>,
        kind: String,
        parts: List<List<MvtPoint>>,
        intermittent: Boolean,
        culvert: Boolean
    ) {
        val encoded = MvtGeometryCodec.encodeLines(parts)
        if (encoded.isEmpty()) return
        out.add(ComposedWater.lineFeature(kind, encoded, intermittent = intermittent, culvert = culvert))
    }

    private fun buildMatcher(
        layer: MvtLayer?,
        context: TileProjectionContext,
        pieceLength: Double,
        bandWidthPx: (String) -> Double?
    ): WaterwayStretches? {
        if (layer == null) return null
        val stretchLines = ArrayList<WaterwayStretchLine>()
        for (feature in layer.features.filter { it.type == MvtGeometryType.LINE_STRING }) {
            val kind = resolveWaterwayKind(feature)
            val bandPx = kind?.let(bandWidthPx)
            if (bandPx != null) {
                val parts = MvtGeometryCodec.decodeLines(feature.geometry)
                    .map { context.projectPoints(it, layer.extent) }
                if (parts.isNotEmpty()) {
                    stretchLines.add(WaterwayStretchLine(parts = parts, reach = bandPx * HALF * context.scale))
                }
            }
        }
        return if (stretchLines.isEmpty()) {
            null
        } else {
            WaterwayStretches(
                lines = stretchLines,
                extent = context.targetExtent,
                pieceLength = pieceLength,
                budget = context.budget
            )
        }
    }

    private fun extractPolygons(layer: MvtLayer, context: TileProjectionContext): List<MvtPolygon> {
        val out = ArrayList<MvtPolygon>()
        for (feature in layer.features) {
            if (feature.type != MvtGeometryType.POLYGON) continue
            for (poly in MvtGeometryCodec.decodePolygons(feature.geometry)) {
                val outer = context.projectPoints(poly.outer, layer.extent)
                val holes = poly.holes.map { context.projectPoints(it, layer.extent) }
                out.add(MvtPolygon(outer, holes))
            }
        }
        return out
    }

    internal fun resolveWaterwayKind(feature: MvtFeature): String? {
        val kind = feature.string(PROP_KIND)
        val detail = feature.string(PROP_KIND_DETAIL)
        return when {
            kind != null && kind in WATERWAY_KINDS -> kind
            kind == LAYER_WATER && detail != null && detail in WATERWAY_KINDS -> detail
            else -> null
        }
    }

    private class TileProjectionContext(
        val tileZoom: Int,
        val targetExtent: Int,
        private val extrasTile: TileAddress?,
        private val targetTile: TileAddress?,
        val budget: VectorTileWorkBudget
    ) {
        val scale: Double = targetExtent.toDouble() / STYLE_TILE_PX

        fun projectPoints(points: List<MvtPoint>, sourceExtent: Int): List<MvtPoint> = when {
            extrasTile != null && targetTile != null && (extrasTile != targetTile || sourceExtent != targetExtent) ->
                MvtGeometryCodec.projectFromParent(points, extrasTile, targetTile, sourceExtent, targetExtent)
            sourceExtent != targetExtent -> {
                val factor = targetExtent.toDouble() / sourceExtent.toDouble()
                points.map { MvtPoint((it.x * factor).toInt(), (it.y * factor).toInt()) }
            }
            else -> points
        }
    }
}

/** One tile's composed water, before it is encoded. */
private class ComposedWater(
    val areas: List<MvtFeature>,
    val intermittentAreas: List<MvtFeature>,
    val lines: List<MvtFeature>
) {
    fun encode(extent: Int): ByteArray {
        val layers = LinkedHashMap<String, MvtLayer>()
        if (areas.isNotEmpty()) {
            layers[OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS] =
                MvtLayer(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS, extent, areas)
        }
        if (intermittentAreas.isNotEmpty()) {
            layers[OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS] =
                MvtLayer(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS, extent, intermittentAreas)
        }
        if (lines.isNotEmpty()) {
            layers[OpenHikesWaterTileComposer.OUTPUT_WATER_LINES] =
                MvtLayer(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES, extent, lines)
        }
        return MapboxVectorTile.encode(MapboxVectorTile(layers))
    }

    companion object {
        /** The basemap's lakes and waterways untouched, in time linear in the tile. */
        fun base(waterLayer: MvtLayer): ComposedWater {
            val areas = ArrayList<MvtFeature>()
            val lines = ArrayList<MvtFeature>()
            for (feature in waterLayer.features) {
                val kind = OpenHikesWaterTileComposer.resolveWaterwayKind(feature)
                when {
                    feature.type == MvtGeometryType.POLYGON -> areas.add(feature)
                    feature.type == MvtGeometryType.LINE_STRING && kind != null ->
                        lines.add(lineFeature(kind, feature.geometry, intermittent = false, culvert = false))
                }
            }
            return ComposedWater(areas = areas, intermittentAreas = emptyList(), lines = lines)
        }

        fun lineFeature(kind: String, geometry: IntArray, intermittent: Boolean, culvert: Boolean): MvtFeature =
            MvtFeature(
                type = MvtGeometryType.LINE_STRING,
                properties = mapOf(
                    OpenHikesWaterTileComposer.PROP_KIND to MvtValue.Text(kind),
                    OpenHikesWaterTileComposer.PROP_INTERMITTENT to MvtValue.Bool(intermittent),
                    OpenHikesWaterTileComposer.PROP_CULVERT to MvtValue.Bool(culvert)
                ),
                geometry = geometry
            )
    }
}

private object WaterwayDimensions {
    const val CULVERT_PIECE_PX = 1.0
    private const val INTERMITTENT_BAND_MARGIN_PX = 2.0
    private const val INTERMITTENT_PIECE_DEEP_PX = 7.0
    private const val INTERMITTENT_PIECE_SHALLOW_PX = 12.0
    private const val INTERMITTENT_DEEP_ZOOM = 12
    private const val RIVER_TUNNEL_MIN_ZOOM = 12
    private const val STREAM_TUNNEL_MIN_ZOOM = 14
    private const val RIVER_Z8 = 0.7
    private const val RIVER_Z9 = 1.2
    private const val RIVER_Z10 = 1.5
    private const val RIVER_Z12 = 2.3
    private const val RIVER_Z13 = 3.0
    private const val RIVER_Z14 = 4.5
    private const val RIVER_Z15 = 6.0
    private const val RIVER_Z16 = 8.0
    private const val RIVER_Z17 = 10.0
    private const val RIVER_Z18 = 12.0
    private const val STREAM_Z12 = 0.8
    private const val STREAM_Z13 = 1.4
    private const val STREAM_Z14 = 2.0
    private const val STREAM_Z15 = 2.5
    private const val STREAM_Z16 = 3.0
    private const val STREAM_Z17 = 3.5
    private const val STREAM_Z18 = 4.0
    private const val CANAL_SCALE = 1.4
    private const val DITCH_Z17 = 3.0
    private const val TUNNEL_PAD_Z15 = 1.5
    private const val TUNNEL_PAD_OTHER = 1.0
    private const val Z8 = 8
    private const val Z9 = 9
    private const val Z10 = 10
    private const val Z11 = 11
    private const val Z12 = 12
    private const val Z13 = 13
    private const val Z14 = 14
    private const val Z15 = 15
    private const val Z16 = 16
    private const val Z17 = 17

    fun intermittentPiecePx(tileZoom: Int): Double =
        if (tileZoom >= INTERMITTENT_DEEP_ZOOM) INTERMITTENT_PIECE_DEEP_PX else INTERMITTENT_PIECE_SHALLOW_PX

    fun intermittentBandPx(kind: String, tileZoom: Int): Double? {
        val width = lineWidthPx(kind, tileZoom) ?: minimumLineWidthPx(kind) ?: return null
        return width + INTERMITTENT_BAND_MARGIN_PX
    }

    fun culvertBandPx(kind: String, tileZoom: Int): Double? {
        val effectiveZoom = maxOf(
            tileZoom,
            if (kind == "river") RIVER_TUNNEL_MIN_ZOOM else STREAM_TUNNEL_MIN_ZOOM
        )
        val outer = tunnelOuterPx(kind, effectiveZoom) ?: return null
        return outer + INTERMITTENT_BAND_MARGIN_PX
    }

    fun minimumLineWidthPx(kind: String): Double? = when (kind) {
        "river" -> RIVER_Z8
        "canal" -> STREAM_Z12 * CANAL_SCALE
        "stream", "ditch", "drain" -> STREAM_Z12
        else -> null
    }

    fun lineWidthPx(kind: String, z: Int): Double? = when (kind) {
        "river" -> if (z < Z8) null else riverWidth(z)
        "canal" -> if (z < Z12) null else streamWidth(z) * CANAL_SCALE
        "stream" -> if (z < Z12) null else streamWidth(z)
        "ditch", "drain" -> if (z < Z12) null else ditchWidth(z)
        else -> null
    }

    fun tunnelOuterPx(kind: String, z: Int): Double? {
        val width = lineWidthPx(kind, z) ?: return null
        return if (kind == "river") {
            if (z >= Z12) width else null
        } else {
            if (z >= Z14) width + (if (z == Z15) TUNNEL_PAD_Z15 else TUNNEL_PAD_OTHER) else null
        }
    }

    private fun riverWidth(z: Int): Double = when (z) {
        Z8 -> RIVER_Z8
        Z9 -> RIVER_Z9
        Z10, Z11 -> RIVER_Z10
        Z12 -> RIVER_Z12
        Z13 -> RIVER_Z13
        Z14 -> RIVER_Z14
        Z15 -> RIVER_Z15
        Z16 -> RIVER_Z16
        Z17 -> RIVER_Z17
        else -> RIVER_Z18
    }

    private fun streamWidth(z: Int): Double = when (z) {
        Z12 -> STREAM_Z12
        Z13 -> STREAM_Z13
        Z14 -> STREAM_Z14
        Z15 -> STREAM_Z15
        Z16 -> STREAM_Z16
        Z17 -> STREAM_Z17
        else -> STREAM_Z18
    }

    private fun ditchWidth(z: Int): Double = when (z) {
        Z12 -> STREAM_Z12
        Z13 -> STREAM_Z13
        Z14, Z15, Z16 -> STREAM_Z14
        else -> DITCH_Z17
    }
}
