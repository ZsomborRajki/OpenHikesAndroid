package app.openhikes.core.data

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A whole 24-bit BMP of two by two pixels, a format Android opens but writes no metadata to. */
internal fun twoByTwoBmp(): ByteArray = ByteBuffer.allocate(70).order(ByteOrder.LITTLE_ENDIAN)
    .put("BM".encodeToByteArray())
    .putInt(70)
    .putInt(0)
    .putInt(54)
    .putInt(40)
    .putInt(2)
    .putInt(2)
    .putShort(1)
    .putShort(24)
    .putInt(0)
    .putInt(16)
    .putInt(2835)
    .putInt(2835)
    .putInt(0)
    .putInt(0)
    .put(ByteArray(16) { 0x7F })
    .array()
