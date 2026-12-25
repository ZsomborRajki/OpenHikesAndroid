package app.openhikes.core.model

/**
 * The index of the first element between [fromIndex] and [toIndex] (exclusive) that [isBefore] does
 * not hold for, or [toIndex] when it holds for them all, found by binary search.
 *
 * The list must be sorted so that every element [isBefore] holds for comes before every one it does
 * not. `partitionPoint { it < target }` is then the first element at or past `target`, and
 * `partitionPoint { it <= target }` the first one past it.
 */
inline fun <T> List<T>.partitionPoint(fromIndex: Int = 0, toIndex: Int = size, isBefore: (T) -> Boolean): Int =
    partitionIndex(fromIndex, toIndex) { isBefore(this[it]) }

/** [List.partitionPoint] over an array, without boxing its numbers. */
inline fun DoubleArray.partitionPoint(fromIndex: Int = 0, toIndex: Int = size, isBefore: (Double) -> Boolean): Int =
    partitionIndex(fromIndex, toIndex) { isBefore(this[it]) }

@PublishedApi
internal inline fun partitionIndex(fromIndex: Int, toIndex: Int, isBefore: (Int) -> Boolean): Int {
    var low = fromIndex
    var high = toIndex
    while (low < high) {
        val middle = (low + high) ushr 1
        if (isBefore(middle)) low = middle + 1 else high = middle
    }
    return low
}
