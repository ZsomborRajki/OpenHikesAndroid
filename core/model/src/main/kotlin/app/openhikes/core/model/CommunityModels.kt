package app.openhikes.core.model

import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlinx.serialization.Serializable

/**
 * Axis-aligned bounding box used for curated OSM trail queries and trail-cell filtering.
 */
@Serializable
data class CuratedTrailBoundingBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    val overpassLiteral: String
        get() = String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f", south, west, north, east)

    val center: GeoCoordinate
        get() = GeoCoordinate(
            latitude = ((south + north) / MIDPOINT_DIVISOR).coerceIn(-MAX_LATITUDE, MAX_LATITUDE),
            longitude = RouteGeometry.normalizedLongitude((west + east) / MIDPOINT_DIVISOR)
        )

    val spanMeters: Double
        get() {
            val midLat = (south + north) / MIDPOINT_DIVISOR
            val midLon = RouteGeometry.normalizedLongitude((west + east) / MIDPOINT_DIVISOR)
            val height = RouteGeometry.distanceMeters(
                GeoCoordinate(south.coerceIn(-MAX_LATITUDE, MAX_LATITUDE), midLon),
                GeoCoordinate(north.coerceIn(-MAX_LATITUDE, MAX_LATITUDE), midLon)
            )
            val width = RouteGeometry.distanceMeters(
                GeoCoordinate(midLat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE), RouteGeometry.normalizedLongitude(west)),
                GeoCoordinate(midLat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE), RouteGeometry.normalizedLongitude(east))
            )
            return max(height, width)
        }

    val areaSquareMeters: Double
        get() {
            val midLat = ((south + north) / MIDPOINT_DIVISOR).coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
            val heightMeters = (north - south).coerceAtLeast(0.0) * RouteGeometry.METERS_PER_DEGREE_LATITUDE
            val cosLat = cos(midLat * PI / HALF_TURN_DEGREES).coerceAtLeast(0.0)
            val widthMeters = (east - west).coerceAtLeast(0.0) * RouteGeometry.METERS_PER_DEGREE_LATITUDE * cosLat
            return heightMeters * widthMeters
        }

    fun intersects(other: CuratedTrailBoundingBox): Boolean =
        other.south <= north && south <= other.north && other.west <= east && west <= other.east

    fun toGeoBoundingBox(): GeoBoundingBox = GeoBoundingBox(
        southLat = south.coerceIn(-MAX_LATITUDE, MAX_LATITUDE),
        westLon = RouteGeometry.normalizedLongitude(west),
        northLat = north.coerceIn(-MAX_LATITUDE, MAX_LATITUDE),
        eastLon = RouteGeometry.normalizedLongitude(east)
    )

    companion object {
        private const val MIDPOINT_DIVISOR = 2.0
        private const val MAX_LATITUDE = 90.0
        private const val HALF_TURN_DEGREES = 180.0

        fun from(coordinates: List<GeoCoordinate>): CuratedTrailBoundingBox? {
            if (coordinates.isEmpty()) return null
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            for (coord in coordinates) {
                if (coord.latitude < minLat) minLat = coord.latitude
                if (coord.latitude > maxLat) maxLat = coord.latitude
                if (coord.longitude < minLon) minLon = coord.longitude
                if (coord.longitude > maxLon) maxLon = coord.longitude
            }
            return CuratedTrailBoundingBox(south = minLat, west = minLon, north = maxLat, east = maxLon)
        }
    }
}

/**
 * Visible map viewport extent carried alongside a [CommunitySearchArea] so area photo searches
 * clip and grid strictly over the visible rectangle above the sheet.
 */
@Serializable
data class CommunityVisibleSpan(val latitudeDelta: Double, val longitudeDelta: Double)

/**
 * Geographic search circle (and optional visible viewport rectangle) for Community trails and
 * Wikimedia Commons area photos. [bounds], when set, is the visible ground the trail search asks
 * about, in place of the spans taken symmetrically around [center].
 */
@Serializable
data class CommunitySearchArea(
    val center: GeoCoordinate,
    val radiusMeters: Double,
    val visibleSpan: CommunityVisibleSpan? = null,
    val bounds: GeoBoundingBox? = null
)

/**
 * Provenance of a listing shown in the Community tab.
 */
@Serializable
enum class CommunityOrigin {
    CURATED,
    COMMUNITY
}

/**
 * Stable identifier scheme and OpenStreetMap URLs shared across iOS and Android for curated trails.
 */
object CommunityIdentity {
    const val CURATED_PREFIX = "osm:r/"
    const val OSM_RELATION_BASE_URL = "https://www.openstreetmap.org/relation/"

    fun curated(relationId: Long): String = "$CURATED_PREFIX$relationId"

    fun relationId(listingId: String): Long? = if (listingId.startsWith(CURATED_PREFIX)) {
        listingId.removePrefix(CURATED_PREFIX).toLongOrNull()?.takeIf { it > 0L }
    } else {
        null
    }

    fun osmRelationUrl(relationId: Long): String = "$OSM_RELATION_BASE_URL$relationId"

    fun osmRelationUrl(listingId: String): String? = relationId(listingId)?.let(::osmRelationUrl)
}

/**
 * Named blaze / waymark color parsed from OpenStreetMap `osmc:symbol` or `colour` tags.
 */
@Serializable
enum class WaymarkColor(val hex: String) {
    BLACK("#222426"),
    BLUE("#1E64B4"),
    BROWN("#795548"),
    GRAY("#757A80"),
    GREEN("#1B7F3B"),
    ORANGE("#D85A17"),
    PURPLE("#7845A8"),
    RED("#C62828"),
    WHITE("#FFFFFF"),
    YELLOW("#D9A404");

    companion object {
        fun fromTag(raw: String?): WaymarkColor? {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
            return when (normalized) {
                "black" -> BLACK
                "blue" -> BLUE
                "brown" -> BROWN
                "gray", "grey" -> GRAY
                "green" -> GREEN
                "orange" -> ORANGE
                "purple", "violet" -> PURPLE
                "red" -> RED
                "white" -> WHITE
                "yellow" -> YELLOW
                else -> null
            }
        }
    }
}

/**
 * Blaze color and/or route reference code painted on signposts along a curated trail.
 */
@Serializable
data class TrailWaymark(val color: WaymarkColor? = null, val ref: String? = null) {
    val isEmpty: Boolean
        get() = color == null && ref.isNullOrBlank()
}

/**
 * Whether a curated trail returns to its trailhead or finishes elsewhere.
 */
@Serializable
enum class TrailShape {
    LOOP,
    POINT_TO_POINT
}

/**
 * Structured hiking facts extracted from an OpenStreetMap `route=hiking` relation.
 */
@Serializable
data class CuratedTrailFacts(
    val waymark: TrailWaymark? = null,
    val shape: TrailShape? = null,
    val from: String? = null,
    val to: String? = null,
    val via: String? = null,
    val operatorName: String? = null,
    val websiteUrl: String? = null
) {
    val isEmpty: Boolean
        get() = (waymark == null || waymark.isEmpty) &&
            shape == null &&
            from.isNullOrBlank() &&
            to.isNullOrBlank() &&
            via.isNullOrBlank() &&
            operatorName.isNullOrBlank() &&
            websiteUrl.isNullOrBlank()

    val betweenText: String?
        get() = when {
            !from.isNullOrBlank() && !to.isNullOrBlank() -> "$from – $to"
            !from.isNullOrBlank() -> from
            !to.isNullOrBlank() -> to
            else -> null
        }
}

/**
 * Assembled OpenStreetMap waymarked hiking relation ready for preview, map drawing, and import.
 */
data class CuratedTrail(
    val relationId: Long,
    val title: String,
    val route: List<RouteCoordinate>,
    val distanceMeters: Double,
    val trailhead: GeoCoordinate?,
    val bounds: CuratedTrailBoundingBox,
    val facts: CuratedTrailFacts = CuratedTrailFacts(),
    val notes: String? = null,
    val hasMeasuredElevation: Boolean = false
) {
    val hasRoute: Boolean
        get() = route.size >= 2

    val pinCoordinate: GeoCoordinate
        get() = trailhead ?: bounds.center

    val listingId: String
        get() = CommunityIdentity.curated(relationId)

    val tintHex: String
        get() = RouteTint.stableForKey(listingId)

    fun toListing(): CommunityListing = CommunityListing(
        id = listingId,
        origin = CommunityOrigin.CURATED,
        title = title,
        distanceMeters = distanceMeters,
        trailhead = trailhead,
        route = route,
        bounds = bounds,
        facts = facts,
        notes = notes,
        relationId = relationId,
        hasMeasuredElevation = hasMeasuredElevation
    )
}

/**
 * Listing displayed in the Community browse list, map pins, and trail preview sheet.
 */
data class CommunityListing(
    val id: String,
    val origin: CommunityOrigin,
    val title: String,
    val distanceMeters: Double,
    val trailhead: GeoCoordinate?,
    val route: List<RouteCoordinate> = emptyList(),
    val bounds: CuratedTrailBoundingBox? = null,
    val facts: CuratedTrailFacts = CuratedTrailFacts(),
    val notes: String? = null,
    val relationId: Long? = null,
    val hasMeasuredElevation: Boolean = false
) {
    val hasRoute: Boolean
        get() = route.size >= 2

    val isListedOnly: Boolean
        get() = !hasRoute && trailhead == null && distanceMeters <= 0.0

    val pinCoordinate: GeoCoordinate?
        get() = trailhead ?: bounds?.center

    val tintHex: String
        get() = RouteTint.stableForKey(id)

    val isCurated: Boolean
        get() = origin == CommunityOrigin.CURATED

    val osmRelationUrl: String?
        get() = relationId?.let(CommunityIdentity::osmRelationUrl) ?: CommunityIdentity.osmRelationUrl(id)
}

/**
 * Cause of an unavailable or partial curated trail search.
 */
enum class CuratedTrailOutage {
    OFFLINE,
    RATE_LIMITED,
    UNAVAILABLE
}

/**
 * User-visible non-fatal notice shown below the *Search This Area* pill when curated search
 * could not reach live data or returned partial coverage.
 */
sealed interface CuratedTrailNotice {
    data object NoTrails : CuratedTrailNotice

    data object Offline : CuratedTrailNotice

    data object RateLimited : CuratedTrailNotice

    data object Unavailable : CuratedTrailNotice

    data class Incomplete(val outage: CuratedTrailOutage) : CuratedTrailNotice

    val isWarning: Boolean
        get() = this !is NoTrails

    companion object {
        fun fromOutage(outage: CuratedTrailOutage, partial: Boolean): CuratedTrailNotice = if (partial) {
            Incomplete(outage)
        } else {
            when (outage) {
                CuratedTrailOutage.OFFLINE -> Offline
                CuratedTrailOutage.RATE_LIMITED -> RateLimited
                CuratedTrailOutage.UNAVAILABLE -> Unavailable
            }
        }
    }
}

/**
 * Outcome returned by [CuratedTrailSource.trails].
 */
sealed interface CuratedTrailOutcome {
    data class Trails(
        val trails: List<CuratedTrail>,
        val isComplete: Boolean = true,
        val outage: CuratedTrailOutage? = null
    ) : CuratedTrailOutcome

    data class Failed(val outage: CuratedTrailOutage) : CuratedTrailOutcome
}

/**
 * Answer of [CuratedTrailSource.trail]: the trail, an answer that it does not exist, or why it
 * could not be asked (offline or Data Saver, a provider wait, or no usable answer), so a direct
 * preview can say which.
 */
sealed interface CuratedTrailLookup {
    data class Found(val trail: CuratedTrail) : CuratedTrailLookup

    data object NotFound : CuratedTrailLookup

    data class Failed(val outage: CuratedTrailOutage) : CuratedTrailLookup

    val trailOrNull: CuratedTrail?
        get() = (this as? Found)?.trail
}

/**
 * Combined Community tab answer pairing listings with an optional partial/outage notice.
 */
data class CommunityNearbyAnswer(
    val listings: List<CommunityListing>,
    val notice: CuratedTrailNotice? = null,
    val failureOutage: CuratedTrailOutage? = null
)

/**
 * Lightweight Overpass `out tags bb` candidate fetched before geometry resolution on wider searches.
 */
data class CuratedListing(
    val relationId: Long,
    val title: String,
    val bounds: CuratedTrailBoundingBox,
    val tags: Map<String, String>
)

/**
 * Result of resolving full member-way geometry for a batch of [CuratedListing] candidates.
 */
data class CuratedCompletion(val trails: List<CuratedTrail>, val failedIds: Set<Long> = emptySet())

/**
 * Reason a [CommunitySearchArea] is refused before issuing any query.
 */
enum class CuratedTrailSearchRefusal {
    NON_FINITE_AREA,
    TOO_WIDE,
    WIDER_THAN_OVERPASS
}

/**
 * Result of copying a curated community trail and its Wikimedia Commons photos into My Hikes.
 *
 * [missingPhotoCount] counts the photos the saved hike is still owed. They stay recorded against
 * the hike until a retry lands them, so the hiker can finish the copy after leaving the preview.
 */
data class CommunityImportOutcome(val hikeId: HikeId, val importedPhotoCount: Int, val missingPhotoCount: Int = 0) {
    val hasPartialPhotoFailures: Boolean
        get() = missingPhotoCount > 0
}

/**
 * Result of copying or retrying Wikimedia Commons photos into an already imported hike, with
 * [missingCount] photos still owed afterwards.
 */
data class CommunityPhotoCopyResult(val importedCount: Int, val missingCount: Int = 0)
