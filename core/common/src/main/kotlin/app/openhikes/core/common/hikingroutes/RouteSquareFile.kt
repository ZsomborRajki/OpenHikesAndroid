package app.openhikes.core.common.hikingroutes

import app.openhikes.core.common.routing.PackedEnvelope
import app.openhikes.core.common.routing.PackedFileException
import app.openhikes.core.common.routing.PackedReader
import app.openhikes.core.common.routing.PackedStringTable
import app.openhikes.core.common.routing.PackedWriter
import app.openhikes.core.model.RouteNetwork

/**
 * Pure-JVM codec for one OpenHikes hiking-routes square (`OHRS` v1), as the tiles of the tile
 * server's `routes-<build>` archive carry it and the iOS app reads it (`RouteSquareFile.swift`).
 *
 * A square holds the ways of OpenStreetMap's `route=hiking` relations cut to the square, each
 * **once**, with the routes it belongs to and the most important network among them. The routes
 * are a table at the top: each one's relation id and the tags a sign is drawn from (`name`, `ref`,
 * `network`, `osmc:symbol`, `colour`). After the envelope:
 *
 * ```
 * scale                          coordinate units in one degree
 * count, then each string        every tag key and value, once
 * count, then each route:
 *     id                         as the step from the route before
 *     count, then each tag       two indices into the strings
 * count, then each line:
 *     network                    a RouteNetwork rank
 *     count, then each route     an index into the routes
 *     count, then each point     as the step from the point written before it, across lines
 * ```
 *
 * Everything is checked on the way in, because a square comes over the network: an index past the
 * routes, a network this build does not know, or a point off the Earth is refused.
 *
 * **Read into few objects.** The overview square over southern Germany is 109,000 ways of two points
 * each. With an object a point and a list a way it took 26 MB to hold decoded, and a map zoomed out
 * over a country reads a dozen like it at once. So a decoded square keeps every point in one array
 * ([PackedPoints]), and ways that carry the same routes share one list of them.
 */
data class RouteSquareFile(val coordinateScale: Int, val routes: List<Route>, val lines: List<Line>) {
    data class Point(val latitude: Int, val longitude: Int)

    /** One `route=hiking` relation with a way in the square. */
    data class Route(val id: Long, val tags: Map<String, String>)

    /** A way, or the part of one, inside the square: [routes] are indices into the file's routes. */
    data class Line(val network: RouteNetwork, val routes: List<Int>, val points: List<Point>)

    fun encode(): ByteArray = PackedEnvelope.encode(MAGIC, FORMAT_VERSION, encodeBody())

    /** The body alone, unpacked: the same bytes the iOS app and the build tool write for the same square. */
    fun encodeBody(): ByteArray {
        val strings = PackedStringTable()
        val table = PackedWriter()
        var previousId = 0L
        for (route in routes) {
            table.writeStep(route.id - previousId)
            previousId = route.id
            val tags = route.tags.entries.sortedBy { it.key }
            table.writeVarint(tags.size.toLong())
            for ((key, value) in tags) {
                table.writeVarint(strings.indexOf(key))
                table.writeVarint(strings.indexOf(value))
            }
        }
        val drawn = PackedWriter()
        var previousLatitude = 0L
        var previousLongitude = 0L
        for (line in lines) {
            drawn.writeVarint(line.network.rank.toLong())
            drawn.writeVarint(line.routes.size.toLong())
            line.routes.forEach { drawn.writeVarint(it.toLong()) }
            drawn.writeVarint(line.points.size.toLong())
            for (point in line.points) {
                drawn.writeStep(point.latitude - previousLatitude)
                drawn.writeStep(point.longitude - previousLongitude)
                previousLatitude = point.latitude.toLong()
                previousLongitude = point.longitude.toLong()
            }
        }
        val body = PackedWriter()
        body.writeVarint(coordinateScale.toLong())
        body.writeStrings(strings)
        body.writeVarint(routes.size.toLong())
        body.writeRaw(table.toByteArray())
        body.writeVarint(lines.size.toLong())
        body.writeRaw(drawn.toByteArray())
        return body.toByteArray()
    }

    companion object {
        const val FORMAT_VERSION = 1

        /** The square a tile server answers "no routes here" with, kept as such. */
        val EMPTY = RouteSquareFile(coordinateScale = 1, routes = emptyList(), lines = emptyList())

        private val MAGIC = "OHRS".encodeToByteArray()
        private const val POLE_DEGREES = 90L
        private const val ANTIMERIDIAN_DEGREES = 180L

        /** Reads a file [encode] (or the iOS app, or the build tool) wrote, or throws [PackedFileException]. */
        fun decode(bytes: ByteArray): RouteSquareFile {
            val reader = PackedReader(PackedEnvelope.decode(bytes, MAGIC, FORMAT_VERSION))
            val scale = reader.readVarint()
            if (scale <= 0L || scale > Int.MAX_VALUE.toLong()) throw PackedFileException.Corrupt
            val strings = reader.readStrings()
            val routes = readRoutes(reader, strings)
            val cursor = PointCursor(unitsPerDegree = scale)
            val shared = SharedRoutes(routes.size)
            val lines = List(reader.readCount()) { readLine(reader, shared, cursor) }
            if (!reader.isAtEnd) throw PackedFileException.Corrupt
            return RouteSquareFile(coordinateScale = scale.toInt(), routes = routes, lines = lines)
        }

        private fun readRoutes(reader: PackedReader, strings: List<String>): List<Route> {
            var id = 0L
            return List(reader.readCount()) {
                id += reader.readStep()
                val tags = LinkedHashMap<String, String>()
                repeat(reader.readCount()) {
                    val key = reader.readIndexedString(strings)
                    tags[key] = reader.readIndexedString(strings)
                }
                Route(id = id, tags = tags)
            }
        }

        private fun readLine(reader: PackedReader, shared: SharedRoutes, cursor: PointCursor): Line {
            val rank = reader.readVarint()
            val network = rank.takeIf { it in 0L..Byte.MAX_VALUE.toLong() }
                ?.let { RouteNetwork.fromRank(it.toInt()) }
                ?: throw PackedFileException.Corrupt
            val routes = shared.read(reader)
            return Line(network = network, routes = routes, points = cursor.steps(reader, reader.readCount()))
        }
    }

    /** Reads each line's routes, one list for all the lines that carry the same ones. */
    private class SharedRoutes(routeCount: Int) {
        private val indices: List<Int> = List(routeCount) { it }
        private val lists = HashMap<List<Int>, List<Int>>()
        private val reading = ArrayList<Int>()

        fun read(reader: PackedReader): List<Int> {
            reading.clear()
            repeat(reader.readCount()) {
                val index = reader.readVarint()
                if (index < 0L || index >= indices.size.toLong()) throw PackedFileException.Corrupt
                reading.add(indices[index.toInt()])
            }
            return lists[reading] ?: ArrayList(reading).also { lists[it] = it }
        }
    }

    /**
     * Where the last point left off, which the next one steps from, and how far a point may be
     * from the equator and from Greenwich before it is not one: held between two bounds rather
     * than measured with `abs`, so the most negative step cannot wrap round to a positive one.
     */
    private class PointCursor(unitsPerDegree: Long) {
        private val pole = POLE_DEGREES * unitsPerDegree
        private val antimeridian = ANTIMERIDIAN_DEGREES * unitsPerDegree
        private val read = ReadPoints()
        private var latitude = 0L
        private var longitude = 0L

        /** The next [count] points, as one line's. */
        fun steps(reader: PackedReader, count: Int): List<Point> {
            val start = read.count
            repeat(count) { step(reader) }
            return PackedPoints(read, start, count)
        }

        private fun step(reader: PackedReader) {
            latitude += reader.readStep()
            longitude += reader.readStep()
            val onEarth = latitude in -pole..pole &&
                longitude in -antimeridian..antimeridian &&
                latitude in Int.MIN_VALUE..Int.MAX_VALUE &&
                longitude in Int.MIN_VALUE..Int.MAX_VALUE
            if (!onEarth) throw PackedFileException.Corrupt
            read.add(latitude.toInt(), longitude.toInt())
        }
    }

    /** Every point read out of one file, each two numbers in one array. */
    private class ReadPoints {
        private var coordinates = IntArray(INITIAL_POINTS * 2)

        var count = 0
            private set

        fun add(latitude: Int, longitude: Int) {
            if (count * 2 == coordinates.size) coordinates = coordinates.copyOf(coordinates.size * 2)
            coordinates[count * 2] = latitude
            coordinates[count * 2 + 1] = longitude
            count += 1
        }

        fun point(index: Int): Point = Point(latitude = coordinates[index * 2], longitude = coordinates[index * 2 + 1])

        private companion object {
            const val INITIAL_POINTS = 1024
        }
    }

    /** One line's points among those [read] with it, each made only when it is asked for. */
    private class PackedPoints(private val read: ReadPoints, private val start: Int, override val size: Int) :
        AbstractList<Point>(),
        RandomAccess {
        override fun get(index: Int): Point {
            if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size points")
            return read.point(start + index)
        }
    }
}
