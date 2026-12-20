package app.openhikes.core.common.community

import app.openhikes.core.common.OverpassRemarkKind
import app.openhikes.core.model.CuratedCompletion
import app.openhikes.core.model.CuratedListing
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailAssembler
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RawTrailWay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Raised when Overpass returns HTTP 200 with a JSON `remark` indicating a quota refusal,
 * aborted/busy query, or other server-side failure rather than a complete result set.
 */
class OverpassRemarkException(val remark: String, val kind: OverpassRemarkKind = OverpassRemarkKind.classify(remark)) :
    Exception("Overpass remark: $remark") {
    val isBusy: Boolean
        get() = kind != OverpassRemarkKind.OTHER
}

/**
 * Pure-JVM JSON decoder for Overpass `out tags bb` and `out geom` responses for curated
 * OpenStreetMap `route=hiking` relations.
 */
object CuratedTrailOverpassDecoder {
    private val json = Json { ignoreUnknownKeys = true }
    private const val MAX_LATITUDE = 90.0
    private const val MAX_LONGITUDE = 180.0

    fun fromListing(bytes: ByteArray): List<CuratedListing> {
        val elements = parseElements(bytes)
        val listings = ArrayList<CuratedListing>(elements.size)
        for (element in elements) {
            parseListingElement(element)?.let(listings::add)
        }
        return listings
    }

    fun fromListingWithLines(bytes: ByteArray): List<CuratedTrail> {
        val elements = parseElements(bytes)
        val trails = ArrayList<CuratedTrail>(elements.size)
        for (element in elements) {
            parseGeometryElement(element)?.let(trails::add)
        }
        return trails
    }

    fun fromGeometry(bytes: ByteArray, requestedIds: Set<Long>): CuratedCompletion {
        val trails = fromListingWithLines(bytes)
        val resolvedIds = trails.mapTo(HashSet()) { it.relationId }
        val failedIds = requestedIds.filterTo(HashSet()) { it !in resolvedIds }
        return CuratedCompletion(trails = trails, failedIds = failedIds)
    }

    /**
     * Converts a listing candidate whose geometry pass was temporarily refused into a listed-only
     * [CuratedTrail] preserving known identity, signpost facts, notes, and bounding box without
     * inventing a trailhead, polyline, or distance.
     */
    fun toListedOnlyTrail(listing: CuratedListing): CuratedTrail = CuratedTrail(
        relationId = listing.relationId,
        title = listing.title,
        route = emptyList(),
        distanceMeters = 0.0,
        trailhead = null,
        bounds = listing.bounds,
        facts = CuratedTrailTags.facts(listing.tags),
        notes = CuratedTrailTags.notes(listing.tags),
        hasMeasuredElevation = false
    )

    private fun parseElements(bytes: ByteArray): JsonArray {
        val root = json.parseToJsonElement(bytes.decodeToString()).jsonObject
        val remark = root["remark"]?.asStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        if (remark != null) {
            throw OverpassRemarkException(remark = remark)
        }
        return (root["elements"] as? JsonArray) ?: JsonArray(emptyList())
    }

    private fun parseListingElement(element: JsonElement): CuratedListing? {
        val obj = (element as? JsonObject)?.takeIf { it["type"]?.asStringOrNull() == "relation" }
        val id = obj?.get("id")?.asLongOrNull()?.takeIf { it > 0L }
        val tags = obj?.let { parseTags(it["tags"] as? JsonObject) }.orEmpty()
        val title = if (id != null && isHikingRoute(tags)) CuratedTrailTags.title(tags) else null
        val bounds = title?.let { parseBounds(obj?.get("bounds") as? JsonObject) }
            ?.takeIf(CuratedTrailQuery::isDayHike)
        return if (id != null && title != null && bounds != null) {
            CuratedListing(relationId = id, title = title, bounds = bounds, tags = tags)
        } else {
            null
        }
    }

    private fun parseGeometryElement(element: JsonElement): CuratedTrail? {
        val obj = (element as? JsonObject)?.takeIf { it["type"]?.asStringOrNull() == "relation" }
        val id = obj?.get("id")?.asLongOrNull()?.takeIf { it > 0L }
        val tags = obj?.let { parseTags(it["tags"] as? JsonObject) }.orEmpty()
        val title = if (id != null && isHikingRoute(tags)) CuratedTrailTags.title(tags) else null
        val members = title?.let { obj?.get("members") as? JsonArray }
            ?.takeIf { it.size <= CuratedTrailQuery.MAXIMUM_MEMBER_COUNT }
        return if (id != null && title != null && members != null) {
            CuratedTrailAssembler.assemble(
                relationId = id,
                title = title,
                tags = tags,
                ways = members.mapNotNull(::parseWayMember),
                facts = CuratedTrailTags.facts(tags),
                notes = CuratedTrailTags.notes(tags)
            )
        } else {
            null
        }
    }

    private fun parseWayMember(element: JsonElement): RawTrailWay? {
        val member = (element as? JsonObject)?.takeIf { it["type"]?.asStringOrNull() == "way" }
        val geometry = member?.get("geometry") as? JsonArray
        val coords = geometry?.mapNotNull(::parsePoint).orEmpty()
        return if (member != null && coords.size >= 2) {
            RawTrailWay(role = member["role"]?.asStringOrNull().orEmpty(), coordinates = coords)
        } else {
            null
        }
    }

    private fun parsePoint(element: JsonElement): GeoCoordinate? {
        val obj = element as? JsonObject
        val lat = obj?.get("lat")?.asDoubleOrNull()
        val lon = obj?.get("lon")?.asDoubleOrNull()
        val valid = lat != null &&
            lon != null &&
            lat.isFinite() &&
            lon.isFinite() &&
            lat in -MAX_LATITUDE..MAX_LATITUDE &&
            lon in -MAX_LONGITUDE..MAX_LONGITUDE
        return if (valid) GeoCoordinate(latitude = lat, longitude = lon) else null
    }

    private fun parseBounds(bounds: JsonObject?): CuratedTrailBoundingBox? {
        val south = bounds?.get("minlat")?.asDoubleOrNull()
        val west = bounds?.get("minlon")?.asDoubleOrNull()
        val north = bounds?.get("maxlat")?.asDoubleOrNull()
        val east = bounds?.get("maxlon")?.asDoubleOrNull()
        val valid = south != null &&
            west != null &&
            north != null &&
            east != null &&
            south.isFinite() &&
            west.isFinite() &&
            north.isFinite() &&
            east.isFinite() &&
            south <= north
        return if (valid) CuratedTrailBoundingBox(south = south, west = west, north = north, east = east) else null
    }

    private fun parseTags(raw: JsonObject?): Map<String, String> {
        if (raw == null) return emptyMap()
        val result = LinkedHashMap<String, String>(raw.size)
        for ((key, value) in raw) {
            value.asStringOrNull()?.let { result[key] = it }
        }
        return result
    }
}

private fun isHikingRoute(tags: Map<String, String>): Boolean = tags["type"] == "route" && tags["route"] == "hiking"

private fun JsonElement.asStringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonElement.asLongOrNull(): Long? = (this as? JsonPrimitive)?.longOrNull

private fun JsonElement.asDoubleOrNull(): Double? = (this as? JsonPrimitive)?.doubleOrNull
