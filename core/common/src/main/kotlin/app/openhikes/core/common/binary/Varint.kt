package app.openhikes.core.common.binary

import java.io.ByteArrayOutputStream

private const val PAYLOAD_BITS = 7
private const val PAYLOAD_MASK = 0x7FL
private const val CONTINUATION_BIT = 0x80

/**
 * Writes [value], read as unsigned, as a LEB128 varint: seven bits a byte, lowest first, with the top
 * bit set on every byte but the last. Protobuf, PMTiles, and OpenHikes's own packed files share it.
 *
 * Reading is not shared: each format's reader refuses broken bytes with its own exception.
 */
internal fun ByteArrayOutputStream.writeVarint(value: Long) {
    var remaining = value
    while ((remaining ushr PAYLOAD_BITS) != 0L) {
        write((remaining and PAYLOAD_MASK).toInt() or CONTINUATION_BIT)
        remaining = remaining ushr PAYLOAD_BITS
    }
    write(remaining.toInt())
}

internal fun ByteArrayOutputStream.writeVarint(value: ULong) = writeVarint(value.toLong())

/** [value] with its sign moved to the lowest bit, so that a small negative number is a short varint. */
internal fun zigZag(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)

internal fun zigZag(value: Long): Long = (value shl 1) xor (value shr Long.SIZE_BITS - 1)
