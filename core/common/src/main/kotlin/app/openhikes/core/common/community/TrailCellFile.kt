package app.openhikes.core.common.community

import app.openhikes.core.common.routing.PackedEnvelope
import app.openhikes.core.common.routing.PackedFileException
import app.openhikes.core.common.routing.PackedReader
import app.openhikes.core.common.routing.PackedStringTable
import app.openhikes.core.common.routing.PackedWriter
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrailAssembler
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeNameMatch
import app.openhikes.core.model.RawTrailRelation
import app.openhikes.core.model.RawTrailWay
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailCellCandidate
import app.openhikes.core.model.TrailCellGrid
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-JVM codec for OpenHikes `OHTC` v1 pre-built curated OSM hiking trail cell files served by
 * `tiles.openhikes.app/trails-<build>/11/<col>/<row>.bin` and offline `-trails-<build>.pmtiles`.
 */
data class TrailCellFile(val relations: List<Relation>, val coordinateScale: Int = STANDARD_COORDINATE_SCALE) {
    data class Point(val latitude: Int, val longitude: Int)

    data class Way(val role: String, val points: List<Point>)

    data class Relation(val id: Long, val tags: Map<String, String>, val ways: List<Way>)

    data class RankedCandidate(val rank: Int, val candidate: TrailCellCandidate)

    fun encode(): ByteArray = PackedEnvelope.encode(MAGIC, FORMAT_VERSION, encodeBody())

    fun encodeBody(): ByteArray {
        val strings = PackedStringTable()
        val written = PackedWriter()
        var previousId = 0L
        var previousLat = 0L
        var previousLon = 0L
        val sorted = relations.sortedBy { it.id }
        for (relation in sorted) {
            written.writeStep(relation.id - previousId)
            previousId = relation.id
            val sortedTags = relation.tags.entries.sortedBy { it.key }
            written.writeVarint(sortedTags.size.toLong())
            for ((key, value) in sortedTags) {
                written.writeVarint(strings.indexOf(key))
                written.writeVarint(strings.indexOf(value))
            }
            written.writeVarint(relation.ways.size.toLong())
            for (way in relation.ways) {
                written.writeVarint(strings.indexOf(way.role))
                written.writeVarint(way.points.size.toLong())
                for (point in way.points) {
                    val lat = point.latitude.toLong()
                    val lon = point.longitude.toLong()
                    written.writeStep(lat - previousLat)
                    written.writeStep(lon - previousLon)
                    previousLat = lat
                    previousLon = lon
                }
            }
        }
        val body = PackedWriter()
        body.writeVarint(coordinateScale.toLong())
        body.writeStrings(strings)
        body.writeVarint(sorted.size.toLong())
        body.writeRaw(written.toByteArray())
        return body.toByteArray()
    }

    companion object {
        const val FORMAT_VERSION = 1
        const val STANDARD_COORDINATE_SCALE = 1_000_000
        val EMPTY = TrailCellFile(relations = emptyList())

        private val MAGIC = byteArrayOf('O'.code.toByte(), 'H'.code.toByte(), 'T'.code.toByte(), 'C'.code.toByte())
        private const val POLE_DEGREES = 90L
        private const val ANTIMERIDIAN_DEGREES = 180L

        fun fromRaw(
            relations: List<RawTrailRelation>,
            coordinateScale: Int = STANDARD_COORDINATE_SCALE
        ): TrailCellFile {
            val scale = coordinateScale.toDouble()
            return TrailCellFile(
                relations = relations.map { rel ->
                    Relation(
                        id = rel.relationId,
                        tags = rel.tags,
                        ways = rel.ways.map { way ->
                            Way(
                                role = way.role,
                                points = way.coordinates.map { coord ->
                                    Point(
                                        latitude = (coord.latitude * scale).roundToInt(),
                                        longitude = (coord.longitude * scale).roundToInt()
                                    )
                                }
                            )
                        }
                    )
                },
                coordinateScale = coordinateScale
            )
        }

        fun decode(bytes: ByteArray): TrailCellFile {
            val body = PackedEnvelope.decode(bytes, MAGIC, FORMAT_VERSION)
            val reader = PackedReader(body)
            val scaleLong = reader.readVarint()
            if (scaleLong <= 0L || scaleLong > Int.MAX_VALUE.toLong()) throw PackedFileException.Corrupt
            val strings = reader.readStrings()
            val count = reader.readCount()
            val cursor = TrailCursor(scaleLong)
            val relations = List(count) { readRelation(reader, strings, cursor) }
            if (!reader.isAtEnd) throw PackedFileException.Corrupt
            return TrailCellFile(relations = relations, coordinateScale = scaleLong.toInt())
        }

        /**
         * Deduplicates relations across [cells], filters to named routes whose member ways
         * intersect [boxes], and ranks candidates by distance from [center] for lazy assembly.
         */
        fun candidatesIn(
            cells: Iterable<TrailCellFile>,
            boxes: List<CuratedTrailBoundingBox>,
            center: GeoCoordinate
        ): List<TrailCellCandidate> {
            if (boxes.isEmpty()) return emptyList()
            val seen = HashSet<Long>()
            val candidates = ArrayList<TrailCellCandidate>()
            for (cell in cells) {
                val scale = cell.coordinateScale.toDouble()
                for (entry in cell.relations) {
                    if (entry.id > 0L && seen.add(entry.id)) {
                        candidateFor(entry, scale, boxes, center)?.let(candidates::add)
                    }
                }
            }
            return candidates
        }

        /**
         * Deduplicates relations across [cells], filters by [HikeNameMatch] BEFORE decoding way
         * coordinates, keeps only routes reaching inside the circle [area] (rejecting corner
         * routes outside the radius), and orders prefix matches ahead of containment matches,
         * nearest to [area.center] among equals.
         */
        fun namedCandidatesIn(
            cells: Iterable<TrailCellFile>,
            query: String,
            area: CommunitySearchArea,
            boxes: List<CuratedTrailBoundingBox>,
            locale: Locale = Locale.getDefault()
        ): List<RankedCandidate> {
            val queryKey = HikeNameMatch.key(query.trim(), locale)
            if (queryKey.isEmpty() || boxes.isEmpty()) return emptyList()
            val seen = HashSet<Long>()
            val ranked = ArrayList<RankedCandidate>()
            for (cell in cells) {
                val scale = cell.coordinateScale.toDouble()
                for (entry in cell.relations) {
                    if (entry.id > 0L && seen.add(entry.id)) {
                        namedCandidateFor(entry, scale, queryKey, locale, area, boxes)?.let(ranked::add)
                    }
                }
            }
            ranked.sortWith(
                compareBy<RankedCandidate> { it.rank }
                    .thenBy { it.candidate.distanceFromCenterMeters }
                    .thenBy { it.candidate.relation.relationId }
            )
            return ranked
        }

        private fun namedCandidateFor(
            entry: Relation,
            scale: Double,
            queryKey: String,
            locale: Locale,
            area: CommunitySearchArea,
            boxes: List<CuratedTrailBoundingBox>
        ): RankedCandidate? {
            val title = entry.takeIf { it.ways.size <= TrailCellGrid.MAXIMUM_MEMBER_COUNT }
                ?.let { CuratedTrailTags.title(it.tags) }
            val matchRank = title?.let {
                HikeNameMatch.rank(nameKey = HikeNameMatch.key(it, locale), queryKey = queryKey)
            }
            val rawWays = if (matchRank != null) decodeWays(entry.ways, scale) else null
            val bounds = rawWays?.let { ways -> CuratedTrailBoundingBox.from(ways.flatMap { it.coordinates }) }
            val inCircle = rawWays != null &&
                bounds != null &&
                CuratedTrailAssembler.relationIntersectsAnyBox(rawWays, boxes) &&
                CuratedTrailAssembler.reachesCircle(bounds, rawWays, area)
            val matched = title != null && matchRank != null
            return if (matched && rawWays != null && inCircle) {
                RankedCandidate(
                    rank = matchRank,
                    candidate = TrailCellCandidate(
                        relation = RawTrailRelation(relationId = entry.id, tags = entry.tags, ways = rawWays),
                        title = title,
                        facts = CuratedTrailTags.facts(entry.tags),
                        notes = CuratedTrailTags.notes(entry.tags),
                        distanceFromCenterMeters = nearestCoordinateDistance(rawWays, area.center)
                    )
                )
            } else {
                null
            }
        }

        private fun decodeWays(ways: List<Way>, scale: Double): List<RawTrailWay> = ways.map { way ->
            RawTrailWay(
                role = way.role,
                coordinates = way.points.map { pt ->
                    GeoCoordinate(latitude = pt.latitude / scale, longitude = pt.longitude / scale)
                }
            )
        }

        private fun candidateFor(
            entry: Relation,
            scale: Double,
            boxes: List<CuratedTrailBoundingBox>,
            center: GeoCoordinate
        ): TrailCellCandidate? {
            val title = if (entry.ways.size <= TrailCellGrid.MAXIMUM_MEMBER_COUNT) {
                CuratedTrailTags.title(entry.tags)
            } else {
                null
            }
            val rawWays = title?.let { decodeWays(entry.ways, scale) }
            val intersects = rawWays != null && CuratedTrailAssembler.relationIntersectsAnyBox(rawWays, boxes)
            return if (title != null && rawWays != null && intersects) {
                TrailCellCandidate(
                    relation = RawTrailRelation(relationId = entry.id, tags = entry.tags, ways = rawWays),
                    title = title,
                    facts = CuratedTrailTags.facts(entry.tags),
                    notes = CuratedTrailTags.notes(entry.tags),
                    distanceFromCenterMeters = nearestCoordinateDistance(rawWays, center)
                )
            } else {
                null
            }
        }

        private fun nearestCoordinateDistance(ways: List<RawTrailWay>, center: GeoCoordinate): Double {
            var best = Double.POSITIVE_INFINITY
            for (way in ways) {
                for (coord in way.coordinates) {
                    val dist = RouteGeometry.distanceMeters(center, coord)
                    if (dist < best) best = dist
                }
            }
            return best
        }

        private fun readRelation(reader: PackedReader, strings: List<String>, cursor: TrailCursor): Relation {
            cursor.relationId += reader.readStep()
            val tagCount = reader.readCount()
            val tags = LinkedHashMap<String, String>(tagCount)
            repeat(tagCount) {
                val key = reader.readIndexedString(strings)
                val value = reader.readIndexedString(strings)
                tags[key] = value
            }
            val wayCount = reader.readCount()
            val ways = List(wayCount) { readWay(reader, strings, cursor) }
            return Relation(id = cursor.relationId, tags = tags, ways = ways)
        }

        private fun readWay(reader: PackedReader, strings: List<String>, cursor: TrailCursor): Way {
            val role = reader.readIndexedString(strings)
            val pointCount = reader.readCount()
            val points = List(pointCount) {
                cursor.latitude += reader.readStep()
                cursor.longitude += reader.readStep()
                cursor.pointOrNull() ?: throw PackedFileException.Corrupt
            }
            return Way(role = role, points = points)
        }
    }

    private class TrailCursor(private val unitsPerDegree: Long) {
        var relationId: Long = 0L
        var latitude: Long = 0L
        var longitude: Long = 0L

        fun pointOrNull(): Point? {
            val pole = POLE_DEGREES * unitsPerDegree
            val antimeridian = ANTIMERIDIAN_DEGREES * unitsPerDegree
            val valid = latitude in -pole..pole &&
                longitude in -antimeridian..antimeridian &&
                latitude in Int.MIN_VALUE..Int.MAX_VALUE &&
                longitude in Int.MIN_VALUE..Int.MAX_VALUE
            return if (valid) Point(latitude.toInt(), longitude.toInt()) else null
        }
    }
}
