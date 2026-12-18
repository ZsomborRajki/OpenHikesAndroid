package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress

/**
 * Draws a deeper tile from one of its ancestors, as MapLibre overzooms a source past its deepest
 * zoom, for a vector source asked for a tile it does not hold but holds the ground above.
 *
 * Every feature's geometry is scaled by `2^dz` and shifted so the child's corner is the origin,
 * which is exact on MVT's integer grid: the first point of a feature is absolute and every later
 * one a delta, so only the first moves and every delta just grows. Winding, rings and properties
 * are untouched. Features that come nowhere near the child (more than [BUFFER_FRACTION] of a tile
 * outside it) are left out, so a child carries roughly its share of the parent; what remains
 * outside the child's square is clipped by MapLibre as it clips any tile's buffer.
 */
object MvtOverzoom {
    /** How far past the child's edge a feature still counts as near it, as a fraction of the extent. */
    private const val BUFFER_FRACTION = 1.0 / 16.0
    private const val COMMAND_MASK = 0x7
    private const val COUNT_SHIFT = 3
    private const val CMD_MOVE_TO = 1
    private const val CMD_LINE_TO = 2
    private const val CMD_CLOSE_PATH = 7

    /**
     * [child]'s part of [parentBytes], the tile [parent] holds. [parent] must be an ancestor of
     * [child]; a tile that is not (or the same tile) comes back as it was.
     */
    fun childOf(parentBytes: ByteArray, parent: TileAddress, child: TileAddress): ByteArray {
        val dz = child.z - parent.z
        if (dz <= 0 || child.overzoomedTo(parent.z) != parent) return parentBytes
        val tile = MapboxVectorTile.decode(parentBytes)
        val layers = tile.layers.mapValues { (_, layer) ->
            val scale = 1L shl dz
            val offsetX = (child.x.toLong() - (parent.x.toLong() shl dz)) * layer.extent
            val offsetY = (child.y.toLong() - (parent.y.toLong() shl dz)) * layer.extent
            val buffer = (layer.extent * BUFFER_FRACTION).toLong()
            val window = -buffer..(layer.extent + buffer)
            layer.copy(
                features = layer.features.mapNotNull { feature ->
                    project(feature.geometry, scale, offsetX, offsetY, window)?.let { geometry ->
                        MvtFeature(
                            type = feature.type,
                            properties = feature.properties,
                            geometry = geometry,
                            id = feature.id
                        )
                    }
                }
            )
        }
        return MapboxVectorTile.encode(MapboxVectorTile(layers))
    }

    /**
     * [geometry] scaled by [scale] and moved by the offsets, or `null` when no point of it lands in
     * [window] on either axis's box, or when it is malformed.
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private fun project(geometry: IntArray, scale: Long, offsetX: Long, offsetY: Long, window: LongRange): IntArray? {
        val out = IntArray(geometry.size)
        var index = 0
        var isFirstPoint = true
        var x = 0L
        var y = 0L
        var minX = Long.MAX_VALUE
        var minY = Long.MAX_VALUE
        var maxX = Long.MIN_VALUE
        var maxY = Long.MIN_VALUE
        while (index < geometry.size) {
            val header = geometry[index]
            out[index++] = header
            val command = header and COMMAND_MASK
            if (command == CMD_CLOSE_PATH) continue
            val count = header ushr COUNT_SHIFT
            if ((command != CMD_MOVE_TO && command != CMD_LINE_TO) || index + count * 2 > geometry.size) return null
            repeat(count) {
                val dx = zigZagDecode(geometry[index]).toLong()
                val dy = zigZagDecode(geometry[index + 1]).toLong()
                x += dx
                y += dy
                val projectedX = x * scale - offsetX
                val projectedY = y * scale - offsetY
                val (outX, outY) = if (isFirstPoint) projectedX to projectedY else dx * scale to dy * scale
                if (outX !in Int.MIN_VALUE..Int.MAX_VALUE || outY !in Int.MIN_VALUE..Int.MAX_VALUE) return null
                out[index] = zigZagEncode(outX.toInt())
                out[index + 1] = zigZagEncode(outY.toInt())
                index += 2
                isFirstPoint = false
                minX = minOf(minX, projectedX)
                minY = minOf(minY, projectedY)
                maxX = maxOf(maxX, projectedX)
                maxY = maxOf(maxY, projectedY)
            }
        }
        val near = !isFirstPoint &&
            maxX >= window.first &&
            minX <= window.last &&
            maxY >= window.first &&
            minY <= window.last
        return out.takeIf { near }
    }

    private fun zigZagDecode(value: Int): Int = (value ushr 1) xor -(value and 1)

    private fun zigZagEncode(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)
}
