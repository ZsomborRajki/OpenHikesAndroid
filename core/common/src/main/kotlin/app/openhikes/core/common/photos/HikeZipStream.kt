package app.openhikes.core.common.photos

import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry

/**
 * ZipInputStream stops just as happily between entries as at the central directory. Keep the
 * last possible end record (including any ZIP comment) as it reads, since even the whole directory
 * may have been read ahead. Only after a successful scan, read through the remaining directory
 * and check its end record against the entries actually seen. The optional credits can come last.
 */
internal class HikeZipStream(input: InputStream) : FilterInputStream(input) {
    private val tail = ByteBuffer.allocate(2 * MAX_END_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private var bytesRead = 0L

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) {
            makeRoom()
            tail.put(value.toByte())
            bytesRead++
        }
        return value
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        makeRoom()
        val count = super.read(bytes, offset, minOf(length, tail.remaining()))
        if (count > 0) {
            tail.put(bytes, offset, count)
            bytesRead += count
        }
        return count
    }

    private fun makeRoom() {
        if (!tail.hasRemaining()) tail.position(MAX_END_BYTES).compact()
    }

    fun isComplete(entries: Int, buffer: ByteArray): Boolean {
        val limit = bytesRead + entries * MAX_DIRECTORY_ENTRY_BYTES + MAX_END_BYTES
        while (bytesRead <= limit) {
            if (read(buffer) < 0) return hasEndRecord(entries)
        }
        return false
    }

    private fun hasEndRecord(entries: Int): Boolean {
        val size = tail.position()
        val first = maxOf(0, size - MAX_END_BYTES)
        return (size - ZipEntry.ENDHDR downTo first).any { start ->
            tail.getInt(start) == ZipEntry.ENDSIG.toInt() &&
                start + ZipEntry.ENDHDR + unsignedShort(start + ZipEntry.ENDCOM) == size &&
                unsignedShort(start + ZipEntry.ENDTOT) == entries &&
                unsignedShort(start + ZipEntry.ENDSUB) == entries &&
                directoryEndsAt(start, entries)
        }
    }

    private fun directoryEndsAt(start: Int, entries: Int): Boolean {
        val offset = tail.getInt(start + ZipEntry.ENDOFF).toUInt().toLong()
        val length = tail.getInt(start + ZipEntry.ENDSIZ).toUInt().toLong()
        return length >= entries * ZipEntry.CENHDR && offset + length == bytesRead - tail.position() + start
    }

    private fun unsignedShort(index: Int): Int = tail.getShort(index).toUShort().toInt()

    private companion object {
        const val MAX_END_BYTES = ZipEntry.ENDHDR + 65_535

        // Each directory entry has three variable-length fields: name, extra data and comment.
        const val MAX_DIRECTORY_ENTRY_BYTES = ZipEntry.CENHDR + 3L * 65_535
    }
}
