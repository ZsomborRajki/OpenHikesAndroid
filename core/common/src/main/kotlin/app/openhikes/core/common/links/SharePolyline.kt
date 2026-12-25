package app.openhikes.core.common.links

import app.openhikes.core.model.RouteCoordinate
import kotlin.math.roundToLong

/**
 * Google's encoded-polyline algorithm as the "openhikes.share" document uses it: for the line's
 * coordinates at six decimals, and on its own for a stream of whole numbers (heights in
 * decimeters, seconds since the first point).
 *
 * Each value is its difference from the one before (the first from zero), zig-zagged, in five-bit
 * chunks from the low end, each written as the character 63 above it with 0x20 set on every chunk
 * but the last. A port of the web reader's `polyline.ts`: it reads text a stranger wrote, so it
 * answers `null` for a character no encoder writes, a value cut off at the end, a value longer
 * than seven chunks, a total past 2^53, or more values than asked for, and never throws.
 */
object SharePolyline {
    /** Six decimals of a degree: about ten centimeters on the ground. */
    const val COORDINATE_FACTOR = 1e6

    /** A pair of degrees, as read; whether it lies on the globe is the caller's to judge. */
    data class Coordinate(val latitude: Double, val longitude: Double)

    /** The coordinates [text] holds at [factor], or `null` when it is not a polyline of at most [limit] points. */
    fun decodeCoordinates(text: String, limit: Int, factor: Double = COORDINATE_FACTOR): List<Coordinate>? =
        readOrNull {
            val differences = readDifferences(text, limit * 2)
            if (differences.size % 2 != 0) notAStream()
            val coordinates = ArrayList<Coordinate>(differences.size / 2)
            var latitude = 0L
            var longitude = 0L
            for (index in 0 until differences.size step 2) {
                latitude = safe(latitude + differences[index])
                longitude = safe(longitude + differences[index + 1])
                coordinates += Coordinate(latitude / factor, longitude / factor)
            }
            coordinates
        }

    /** The whole numbers [text] holds, or `null` when it is not a stream of at most [limit] of them. */
    fun decodeIntegers(text: String, limit: Int): List<Long>? = readOrNull {
        var total = 0L
        readDifferences(text, limit).map { difference ->
            total = safe(total + difference)
            total
        }
    }

    /** [route]'s coordinates at [COORDINATE_FACTOR], as [decodeCoordinates] reads them. */
    fun encodeCoordinates(route: List<RouteCoordinate>): String = buildString(route.size * COORDINATE_LENGTH) {
        var before = Spot(0L, 0L)
        for (point in route) {
            val spot = spotOf(point)
            appendDifference(spot.latitude - before.latitude)
            appendDifference(spot.longitude - before.longitude)
            before = spot
        }
    }

    /** [values] as [decodeIntegers] reads them. */
    fun encodeIntegers(values: List<Long>): String = buildString(values.size * 2) {
        var before = 0L
        for (value in values) {
            appendDifference(value - before)
            before = value
        }
    }

    /** Where a point is once written: two points of one spot are one place to a reader. */
    internal data class Spot(val latitude: Long, val longitude: Long)

    internal fun spotOf(point: RouteCoordinate): Spot = Spot(
        latitude = (point.latitude * COORDINATE_FACTOR).roundToLong(),
        longitude = (point.longitude * COORDINATE_FACTOR).roundToLong()
    )

    private fun StringBuilder.appendDifference(difference: Long) {
        var remaining = if (difference < 0) (difference shl 1).inv() else difference shl 1
        while (remaining >= CONTINUES) {
            append(((CONTINUES or (remaining and DIGIT_MASK.toLong()).toInt()) + CHARACTER_OFFSET).toChar())
            remaining = remaining shr DIGIT_BITS
        }
        append((remaining.toInt() + CHARACTER_OFFSET).toChar())
    }

    private class NotAStream : Exception()

    private fun notAStream(): Nothing = throw NotAStream()

    private fun <T> readOrNull(read: () -> T): T? = try {
        read()
    } catch (_: NotAStream) {
        null
    }

    private fun readDifferences(text: String, limit: Int): LongArray {
        val differences = LongArray(minOf(text.length, limit))
        var count = 0
        var position = 0
        while (position < text.length) {
            if (count == limit) notAStream()
            var zigZagged = 0L
            var chunks = 0
            do {
                if (chunks == MAXIMUM_CHUNKS) notAStream()
                val code = (text.getOrNull(position + chunks) ?: notAStream()).code - CHARACTER_OFFSET
                if (code !in 0 until 2 * CONTINUES) notAStream()
                zigZagged = zigZagged or ((code and DIGIT_MASK).toLong() shl (DIGIT_BITS * chunks))
                chunks += 1
            } while (code >= CONTINUES)
            differences[count] = if (zigZagged and 1L == 0L) zigZagged shr 1 else -((zigZagged + 1) shr 1)
            count += 1
            position += chunks
        }
        return differences.copyOf(count)
    }

    private fun safe(value: Long): Long = if (isSafe(value)) value else notAStream()

    private fun isSafe(value: Long): Boolean = value in -MAXIMUM_SAFE_INTEGER..MAXIMUM_SAFE_INTEGER

    /** About what a point takes, to size the text by. */
    private const val COORDINATE_LENGTH = 8
    private const val CHARACTER_OFFSET = 63
    private const val CONTINUES = 0x20
    private const val DIGIT_MASK = 0x1f
    private const val DIGIT_BITS = 5

    /** Seven chunks: 35 bits, more than any difference the document holds. */
    private const val MAXIMUM_CHUNKS = 7

    /** The largest whole number a JavaScript reader holds exactly, as the web reader checks. */
    private const val MAXIMUM_SAFE_INTEGER = 9_007_199_254_740_991L
}
