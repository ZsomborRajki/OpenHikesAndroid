package app.openhikes.core.common.vectortile

import app.openhikes.core.model.CARTO_ZOOM_OFFSET
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * OpenStreetMap Carto's point rules, compiled alongside the two sprite palettes by
 * core/map/tools/carto_points.py. Read once on the label tile worker, never during composition.
 * The extras give areas as a fraction of a 256-pixel world. At the same geographic scale,
 * MapLibre's 512-dp world shows Carto zoom z + 1. Write the resulting zooms into the tile so
 * a z14 offline tile can gain detail on overzoom.
 */
internal object OpenHikesPointCatalog {
    private const val AREA_FACTOR = 4.0
    private const val AMENITY_ZOOM = 15
    private const val PARKING_ZOOM = 14
    private const val PARKING_NAME_ZOOM = 16
    private val ELEMENT_TYPES = 1L..3L
    private const val TYPE_SHIFT = 44
    private const val ID_RADIX = 10L

    /** Room for every [Look.rank] of one trail zoom, the largest being that of an unranked point. */
    private const val TRAIL_ZOOM_STRIDE = OpenHikesLabelCategory.NO_LAST_ZOOM + 1.0

    @Serializable
    private class Table(
        val source: String,
        val restrictedAccess: Set<String>,
        val areaLimit: Double,
        val entries: List<Entry>
    )

    /**
     * [trailZoom] is the Carto zoom iOS shows a trail sign, a map board, a bench or a bin from, one or
     * two before Carto's own `iconZoom` (its `VectorTilePointStyle.trailIcons`). Only the icon comes
     * early, only in the room everything else leaves ([OpenHikesIconTurn.EARLY]), and never for a
     * point whose access is restricted. Benches already start earlier than that on Android.
     */
    @Serializable
    private class Entry(
        val kind: String,
        val detail: String? = null,
        val named: Boolean? = null,
        val low: Boolean = false,
        val trailZoom: Int? = null,
        val normal: Variants,
        val restricted: Variants? = null
    )

    @Serializable
    private class Variants(val point: Style, val areas: List<Area> = emptyList())

    @Serializable
    private class Area(val above: Double, val style: Style)

    @Serializable
    class Style(
        val icon: String? = null,
        val iconZoom: Int? = null,
        val smallIcon: String? = null,
        val smallZoom: Int? = null,
        val nameZoom: Int? = null,
        val opacity: Float = 1f,
        val ink: String? = null,
        val darkInk: String? = null,
        val nameOpacity: Float = 1f
    )

    private val table by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/openhikes-point-rules.json"))
        stream.bufferedReader().use { Json.decodeFromString<Table>(it.readText()) }
    }
    private val byKind by lazy { table.entries.groupBy { it.kind } }

    /** The Carto [zoom] iOS brings a kind forward to, which it does only for a point that [isOpen] to everyone. */
    class Trail(val zoom: Int, val isOpen: Boolean)

    class Look(
        val style: Style,
        val iconZoom: Int,
        val smallZoom: Int,
        val nameZoom: Int,
        val maxZoom: Int,
        val low: Boolean,
        val rank: Double,
        private val trail: Trail?
    ) {
        /** The first zoom the icon is drawn at in spare room, where that is before [iconZoom]. */
        val earlyZoom: Int = trail?.takeIf { it.isOpen }?.zoom?.minus(CARTO_ZOOM_OFFSET)
            ?: OpenHikesLabelCategory.NO_LAST_ZOOM

        /**
         * Which icon of one [turn] claims its room first, lowest first, as iOS's
         * `VectorTilePoints.Rank` has it: gates before benches and benches before bins, a guidepost or
         * a map before a board, and then by [rank].
         */
        fun order(turn: OpenHikesIconTurn): Double =
            if (turn == OpenHikesIconTurn.MAIN) rank else (trail?.zoom ?: 0) * TRAIL_ZOOM_STRIDE + rank
    }

    fun contains(kind: String?): Boolean = kind in byKind

    fun look(feature: MvtFeature, named: Boolean): Look? {
        val kind = feature.string("kind")
        val entry = entry(kind, feature.string("kind_detail"), named) ?: return null
        val restricted = feature.string("access") in table.restrictedAccess
        val variants = entry.restricted?.takeIf { restricted } ?: entry.normal
        val area = feature.number("area")?.takeIf { it.isFinite() && it > 0 }
        // Swift's VectorTilePoints.Rank gives larger areas room first, then points in archive
        // min_zoom order. Using min_zoom as a cutoff hid the stops in the Innsbruck sample
        // until z18, two zooms after Carto shows the full symbol.
        val rank = area?.let { -it } ?: feature.number("min_zoom")?.takeIf { it.isFinite() && it >= 0.0 }
            ?: OpenHikesLabelCategory.NO_LAST_ZOOM.toDouble()
        val limit = area?.let { areaZoom(it, table.areaLimit, inclusive = true) }
            ?: OpenHikesLabelCategory.NO_LAST_ZOOM
        val trail = entry.trailZoom?.let { Trail(zoom = it, isOpen = !restricted) }
        val look = variants.resolve(area, entry, rank, limit, trail)
        return look.takeIf {
            minOf(it.earlyZoom, it.smallZoom, it.iconZoom) < limit || named && it.nameZoom < limit
        }
    }

    private fun entry(kind: String?, detail: String?, hasName: Boolean): Entry? {
        val entries = byKind[kind] ?: return null
        fun Entry.matches() = named == null || named == hasName
        return entries.firstOrNull { it.detail == detail && it.matches() }
            ?: entries.firstOrNull { it.detail == null && it.matches() }
    }

    /** Keep Android’s earlier amenities and trail-side parking. Street parking follows Carto. */
    private fun Variants.resolve(area: Double?, entry: Entry, rank: Double, limit: Int, trail: Trail?): Look {
        var icon = firstZoom(area) { it.iconZoom }
        var name = firstZoom(area) { it.nameZoom }
        var small = point.smallZoom?.minus(CARTO_ZOOM_OFFSET) ?: OpenHikesLabelCategory.NO_LAST_ZOOM
        when (val category = OpenHikesLabelCategory.poi(entry.kind)) {
            null -> if (entry.kind == "bench" || entry.kind == "picnic_table") icon = AMENITY_ZOOM
            OpenHikesLabelCategory.PARKING -> if (point.icon == "carto-amenity-parking") {
                icon = minOf(icon, PARKING_ZOOM)
                name = minOf(name, PARKING_NAME_ZOOM)
            }
            else -> {
                if (point.smallIcon != null) small = AMENITY_ZOOM else icon = AMENITY_ZOOM
                name = minOf(name, category.firstZoom)
            }
        }
        return Look(
            style = point,
            iconZoom = icon,
            smallZoom = small,
            nameZoom = name,
            maxZoom = limit,
            low = entry.low,
            rank = rank,
            trail = trail
        )
    }

    /** The first integer zoom where the area strictly exceeds the range's pixel threshold. */
    private inline fun Variants.firstZoom(area: Double?, zoom: (Style) -> Int?): Int {
        var first = zoom(point)?.minus(CARTO_ZOOM_OFFSET) ?: OpenHikesLabelCategory.NO_LAST_ZOOM
        if (area != null) {
            for (range in areas) {
                val start = zoom(range.style) ?: continue
                val largeEnough = areaZoom(area, range.above, inclusive = false)
                first = minOf(first, maxOf(largeEnough, start - CARTO_ZOOM_OFFSET))
            }
        }
        return first
    }

    /** Scaling by four is exact, including for areas one floating-point step above a cutoff. */
    private fun areaZoom(area: Double, threshold: Double, inclusive: Boolean): Int {
        var pixels = Math.scalb(area, 2 * CARTO_ZOOM_OFFSET)
        for (zoom in 0 until OpenHikesLabelCategory.NO_LAST_ZOOM) {
            if (pixels > threshold || inclusive && pixels == threshold) return zoom
            pixels *= AREA_FACTOR
        }
        return OpenHikesLabelCategory.NO_LAST_ZOOM
    }

    /** Planetiler extras encode element * 10 + type, Protomaps puts the type above bit 43. */
    fun basemapId(id: Long): Long? {
        val element = id / ID_RADIX
        val type = id % ID_RADIX
        return if (type in ELEMENT_TYPES && element < (1L shl TYPE_SHIFT)) (type shl TYPE_SHIFT) or element else null
    }
}
