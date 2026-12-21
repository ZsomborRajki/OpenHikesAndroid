package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress

private const val WIRE_POLYGON = 3

/**
 * Geometry type encoded by Mapbox Vector Tile v2.1 features.
 */
enum class MvtGeometryType(val wireValue: Int) {
    UNKNOWN(0),
    POINT(1),
    LINE_STRING(2),
    POLYGON(WIRE_POLYGON);

    companion object {
        fun fromWireValue(wireValue: Int): MvtGeometryType =
            entries.firstOrNull { it.wireValue == wireValue } ?: UNKNOWN
    }
}

/**
 * Typed feature property value from a Mapbox Vector Tile v2.1 layer.
 */
sealed interface MvtValue {
    data class Text(val value: String) : MvtValue

    data class FloatNum(val value: Float) : MvtValue

    data class DoubleNum(val value: Double) : MvtValue

    data class IntNum(val value: Long) : MvtValue

    data class UintNum(val value: Long) : MvtValue

    data class SintNum(val value: Long) : MvtValue

    data class Bool(val value: Boolean) : MvtValue
}

data class MvtPoint(val x: Int, val y: Int)

data class MvtPolygon(val outer: List<MvtPoint>, val holes: List<List<MvtPoint>> = emptyList())

class MvtFeature(
    val type: MvtGeometryType,
    val properties: Map<String, MvtValue>,
    val geometry: IntArray,
    val id: Long? = null
) {
    fun string(key: String): String? = (properties[key] as? MvtValue.Text)?.value

    fun number(key: String): Double? = when (val value = properties[key]) {
        is MvtValue.DoubleNum -> value.value
        is MvtValue.FloatNum -> value.value.toDouble()
        is MvtValue.IntNum -> value.value.toDouble()
        is MvtValue.UintNum -> value.value.toDouble()
        is MvtValue.SintNum -> value.value.toDouble()
        else -> null
    }

    fun boolean(key: String): Boolean = when (val value = properties[key]) {
        is MvtValue.Bool -> value.value
        is MvtValue.IntNum -> value.value != 0L
        is MvtValue.UintNum -> value.value != 0L
        is MvtValue.SintNum -> value.value != 0L
        is MvtValue.FloatNum -> value.value != 0f
        is MvtValue.DoubleNum -> value.value != 0.0
        else -> false
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MvtFeature) return false
        return type == other.type &&
            properties == other.properties &&
            geometry.contentEquals(other.geometry) &&
            id == other.id
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = HASH_PRIME * result + properties.hashCode()
        result = HASH_PRIME * result + geometry.contentHashCode()
        result = HASH_PRIME * result + (id?.hashCode() ?: 0)
        return result
    }

    private companion object {
        const val HASH_PRIME = 31
    }
}

data class MvtLayer(val name: String, val extent: Int = MapboxVectorTile.DEFAULT_EXTENT, val features: List<MvtFeature>)

data class MapboxVectorTile(val layers: Map<String, MvtLayer>) {
    companion object {
        const val DEFAULT_EXTENT = 4096
        const val LAYER_VERSION = 2

        fun decode(
            bytes: ByteArray,
            layerNames: Set<String>? = null,
            propertyKeys: Set<String>? = null
        ): MapboxVectorTile = MvtWireReader.decode(bytes, layerNames, propertyKeys)

        fun encode(tile: MapboxVectorTile): ByteArray = MvtWireWriter.encode(tile)
    }
}

class MapboxVectorTileException(message: String) : IllegalArgumentException(message)

/**
 * Decodes and encodes MVT v2.1 command-integer geometries.
 */
object MvtGeometryCodec {
    private const val COMMAND_MASK = 0x7
    private const val COUNT_SHIFT = 3
    private const val CMD_MOVE_TO = 1
    private const val CMD_LINE_TO = 2
    private const val CMD_CLOSE_PATH = 7
    private const val MIN_POLYLINE_POINTS = 2
    private const val MIN_RING_POINTS = 3

    fun decodeLines(geometry: IntArray): List<List<MvtPoint>> {
        val parts = ArrayList<MutableList<MvtPoint>>()
        walk(geometry) { command, x, y ->
            when (command) {
                CMD_MOVE_TO -> parts.add(arrayListOf(MvtPoint(x, y)))
                CMD_LINE_TO -> parts.lastOrNull()?.add(MvtPoint(x, y))
            }
        }
        return parts.filter { it.size >= MIN_POLYLINE_POINTS }
    }

    fun decodePolygons(geometry: IntArray): List<MvtPolygon> = MvtPolygonGeometryHelper.decodePolygons(geometry)

    fun encodeLines(parts: List<List<MvtPoint>>): IntArray {
        val nonEmpty = parts.filter { it.size >= MIN_POLYLINE_POINTS }
        if (nonEmpty.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>(nonEmpty.sumOf { it.size * 2 + 2 })
        val cursor = intArrayOf(0, 0)
        for (part in nonEmpty) {
            appendMoveAndLine(out, part, cursor)
        }
        return out.toIntArray()
    }

    fun encodePolygons(polygons: List<MvtPolygon>): IntArray = MvtPolygonGeometryHelper.encodePolygons(polygons)

    fun projectFromParent(
        points: List<MvtPoint>,
        parentTile: TileAddress,
        targetTile: TileAddress,
        parentExtent: Int,
        targetExtent: Int
    ): List<MvtPoint> = MvtPolygonGeometryHelper.projectFromParent(
        points = points,
        parentTile = parentTile,
        targetTile = targetTile,
        parentExtent = parentExtent,
        targetExtent = targetExtent
    )

    fun twiceSignedArea(ring: List<MvtPoint>): Long = MvtPolygonGeometryHelper.twiceSignedArea(ring)

    internal fun cleanRing(points: List<MvtPoint>): List<MvtPoint>? {
        val deduped = ArrayList<MvtPoint>(points.size)
        for (pt in points) {
            if (deduped.isEmpty() || deduped.last() != pt) {
                deduped.add(pt)
            }
        }
        if (deduped.size >= 2 && deduped.first() == deduped.last()) {
            deduped.removeAt(deduped.lastIndex)
        }
        return deduped.takeIf { it.size >= MIN_RING_POINTS }
    }

    internal fun appendMoveAndLine(out: MutableList<Int>, points: List<MvtPoint>, cursor: IntArray) {
        out.add(command(CMD_MOVE_TO, 1))
        val first = points.first()
        out.add(zigZagEncode(first.x - cursor[0]))
        out.add(zigZagEncode(first.y - cursor[1]))
        cursor[0] = first.x
        cursor[1] = first.y
        out.add(command(CMD_LINE_TO, points.size - 1))
        for (i in 1 until points.size) {
            val pt = points[i]
            out.add(zigZagEncode(pt.x - cursor[0]))
            out.add(zigZagEncode(pt.y - cursor[1]))
            cursor[0] = pt.x
            cursor[1] = pt.y
        }
    }

    internal inline fun walk(geometry: IntArray, visit: (command: Int, x: Int, y: Int) -> Unit) {
        var index = 0
        var cursorX = 0
        var cursorY = 0
        while (index < geometry.size) {
            val header = geometry[index++]
            val cmd = header and COMMAND_MASK
            val count = header ushr COUNT_SHIFT
            if (cmd == CMD_CLOSE_PATH) {
                visit(CMD_CLOSE_PATH, 0, 0)
                continue
            }
            val invalidCmd = cmd != CMD_MOVE_TO && cmd != CMD_LINE_TO
            val truncated = count == 0 || index + count * 2 > geometry.size
            if (invalidCmd || truncated) {
                return
            }
            repeat(count) {
                cursorX += (geometry[index] ushr 1) xor -(geometry[index] and 1)
                cursorY += (geometry[index + 1] ushr 1) xor -(geometry[index + 1] and 1)
                index += 2
                visit(cmd, cursorX, cursorY)
            }
        }
    }

    internal fun command(id: Int, count: Int): Int = (id and COMMAND_MASK) or (count shl COUNT_SHIFT)

    private fun zigZagEncode(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)
}

private object MvtPolygonGeometryHelper {
    private const val CMD_MOVE_TO = 1
    private const val CMD_LINE_TO = 2
    private const val CMD_CLOSE_PATH = 7
    private const val MIN_RING_POINTS = 3

    fun decodePolygons(geometry: IntArray): List<MvtPolygon> {
        val rings = extractClosedRings(geometry)
        val polygons = ArrayList<MvtPolygon>()
        var currentOuter: List<MvtPoint>? = null
        val currentHoles = ArrayList<List<MvtPoint>>()
        for (rawRing in rings) {
            val area = twiceSignedArea(rawRing)
            if (area == 0L) continue
            if (currentOuter == null && area < 0L) {
                currentOuter = rawRing.asReversed()
            } else if (area > 0L) {
                currentOuter?.let { polygons.add(MvtPolygon(it, currentHoles.toList())) }
                currentOuter = rawRing
                currentHoles.clear()
            } else {
                currentHoles.add(rawRing)
            }
        }
        currentOuter?.let { polygons.add(MvtPolygon(it, currentHoles.toList())) }
        return polygons
    }

    fun encodePolygons(polygons: List<MvtPolygon>): IntArray {
        if (polygons.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>()
        val cursor = intArrayOf(0, 0)
        for (polygon in polygons) {
            val outer = MvtGeometryCodec.cleanRing(polygon.outer) ?: continue
            val orientedOuter = if (twiceSignedArea(outer) < 0L) outer.asReversed() else outer
            MvtGeometryCodec.appendMoveAndLine(out, orientedOuter, cursor)
            out.add(MvtGeometryCodec.command(CMD_CLOSE_PATH, 1))
            for (hole in polygon.holes) {
                val cleaned = MvtGeometryCodec.cleanRing(hole) ?: continue
                val orientedHole = if (twiceSignedArea(cleaned) > 0L) cleaned.asReversed() else cleaned
                MvtGeometryCodec.appendMoveAndLine(out, orientedHole, cursor)
                out.add(MvtGeometryCodec.command(CMD_CLOSE_PATH, 1))
            }
        }
        return out.toIntArray()
    }

    fun projectFromParent(
        points: List<MvtPoint>,
        parentTile: TileAddress,
        targetTile: TileAddress,
        parentExtent: Int,
        targetExtent: Int
    ): List<MvtPoint> {
        val scaleToTarget = targetExtent.toDouble() / parentExtent.toDouble()
        val dz = targetTile.z - parentTile.z
        val result = if (dz <= 0) {
            if (parentExtent == targetExtent) {
                points
            } else {
                points.map { pt ->
                    MvtPoint(
                        x = kotlin.math.round(pt.x * scaleToTarget).toInt(),
                        y = kotlin.math.round(pt.y * scaleToTarget).toInt()
                    )
                }
            }
        } else {
            val zoomScale = 1L shl dz
            val subX = targetTile.x.toLong() - (parentTile.x.toLong() shl dz)
            val subY = targetTile.y.toLong() - (parentTile.y.toLong() shl dz)
            points.map { pt ->
                val scaledX = pt.x.toDouble() * zoomScale * scaleToTarget - subX * targetExtent.toDouble()
                val scaledY = pt.y.toDouble() * zoomScale * scaleToTarget - subY * targetExtent.toDouble()
                MvtPoint(kotlin.math.round(scaledX).toInt(), kotlin.math.round(scaledY).toInt())
            }
        }
        return result
    }

    fun twiceSignedArea(ring: List<MvtPoint>): Long {
        if (ring.size < MIN_RING_POINTS) return 0L
        var sum = 0L
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            sum += a.x.toLong() * b.y.toLong() - b.x.toLong() * a.y.toLong()
        }
        return sum
    }

    private fun extractClosedRings(geometry: IntArray): List<List<MvtPoint>> {
        val rings = ArrayList<List<MvtPoint>>()
        val current = ArrayList<MvtPoint>()
        MvtGeometryCodec.walk(geometry) { command, x, y ->
            when (command) {
                CMD_MOVE_TO -> {
                    MvtGeometryCodec.cleanRing(current)?.let(rings::add)
                    current.clear()
                    current.add(MvtPoint(x, y))
                }
                CMD_LINE_TO -> current.add(MvtPoint(x, y))
                CMD_CLOSE_PATH -> {
                    MvtGeometryCodec.cleanRing(current)?.let(rings::add)
                    current.clear()
                }
            }
        }
        MvtGeometryCodec.cleanRing(current)?.let(rings::add)
        return rings
    }
}
