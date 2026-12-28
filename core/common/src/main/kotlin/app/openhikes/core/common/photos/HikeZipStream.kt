package app.openhikes.core.common.photos

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * ZipInputStream validates payloads but stops between entries even if the transfer was interrupted.
 * Capture each local header before reading the payload and take the validated sizes and CRC after.
 * A rolling window covers the largest header plus one capped read ahead, so the directory can be
 * replayed from its exact start even if ZipInputStream already buffered the entire remainder.
 */
internal class HikeZipStream(input: InputStream) : FilterInputStream(input) {
    private val tail = ByteBuffer.allocate(2 * WINDOW).order(ByteOrder.LITTLE_ENDIAN)
    private var bytesRead = 0L
    private val directory = HikeZipDirectory()
    private var offset = 0L
    private var pending: ZipEntry? = null
    private var flags = 0
    private var dataStart = 0L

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
        val count = super.read(bytes, offset, minOf(length, tail.remaining(), MAX_READ))
        if (count > 0) {
            tail.put(bytes, offset, count)
            bytesRead += count
        }
        return count
    }

    private fun makeRoom() {
        if (!tail.hasRemaining()) tail.position(WINDOW).compact()
    }

    private fun index(position: Long): Int {
        val behind = bytesRead - position
        require(behind in 0L..tail.position().toLong())
        return tail.position() - behind.toInt()
    }

    fun nextEntry(zip: ZipInputStream): ZipEntry? {
        pending?.let(::record)
        val entry = zip.nextEntry ?: return null
        val start = index(offset)
        require(start + ZipEntry.LOCHDR <= tail.position() && tail.word(start) == ZipEntry.LOCSIG)
        flags = tail.shortAt(start + ZipEntry.LOCFLG)
        val nameLength = tail.shortAt(start + ZipEntry.LOCNAM)
        dataStart = offset + ZipEntry.LOCHDR + nameLength + tail.shortAt(start + ZipEntry.LOCEXT)
        pending = entry
        return entry
    }

    private fun record(entry: ZipEntry) {
        directory.add(offset, flags, entry)
        offset = dataStart + entry.compressedSize
        if (flags and HAS_DESCRIPTOR != 0) {
            val descriptor = index(offset)
            require(descriptor + ZipEntry.EXTHDR - Int.SIZE_BYTES <= tail.position())
            // The signature preceding the descriptor's CRC and sizes is optional.
            offset += ZipEntry.EXTHDR
            if (tail.word(descriptor) != ZipEntry.EXTSIG) offset -= Int.SIZE_BYTES
        }
    }

    fun isComplete(): Boolean {
        val start = index(offset)
        val replay = ByteArrayInputStream(tail.array(), start, tail.position() - start)
        return directory.matches(DataInputStream(SequenceInputStream(replay, `in`)), offset)
    }

    private companion object {
        const val MAX_READ = 8192
        const val WINDOW = ZipEntry.LOCHDR + 2 * 65_535 + MAX_READ
        const val HAS_DESCRIPTOR = 8
    }
}

/** Directory order can differ from local order. Each offset must be claimed exactly once. */
private class HikeZipDirectory {
    private val entries = mutableMapOf<Long, LocalEntry>()
    private val digest = MessageDigest.getInstance("SHA-256")

    // Keep a fixed-size fingerprint per name, even for thousands of 64 KiB names.
    private class LocalEntry(
        val name: ByteArray,
        val flags: Int,
        val method: Int,
        val crc: Long,
        val compressed: Long,
        val size: Long
    ) {
        fun matches(header: ByteBuffer): Boolean = flags == header.shortAt(ZipEntry.CENFLG) &&
            method == header.shortAt(ZipEntry.CENHOW) &&
            crc == header.word(ZipEntry.CENCRC) &&
            compressed == header.word(ZipEntry.CENSIZ) &&
            size == header.word(ZipEntry.CENLEN)
    }

    fun add(offset: Long, flags: Int, entry: ZipEntry) {
        val name = digest.digest(entry.name.encodeToByteArray())
        entries[offset] = LocalEntry(name, flags, entry.method, entry.crc, entry.compressedSize, entry.size)
    }

    fun matches(input: DataInputStream, offset: Long): Boolean {
        val count = entries.size
        val header = ByteBuffer.allocate(ZipEntry.CENHDR).order(ByteOrder.LITTLE_ENDIAN)
        val buffer = ByteArray(65_535)
        var length = 0L
        repeat(count) {
            input.readFully(header.array())
            require(header.word(0) == ZipEntry.CENSIG && header.shortAt(ZipEntry.CENDSK) == 0)
            val local = requireNotNull(entries.remove(header.word(ZipEntry.CENOFF)))
            require(local.matches(header))

            val name = header.shortAt(ZipEntry.CENNAM)
            input.readFully(buffer, 0, name)
            digest.update(buffer, 0, name)
            require(local.name.contentEquals(digest.digest()))
            val extra = header.shortAt(ZipEntry.CENEXT)
            val comment = header.shortAt(ZipEntry.CENCOM)
            input.readFully(buffer, 0, extra)
            input.readFully(buffer, 0, comment)
            length += ZipEntry.CENHDR + name + extra + comment
        }

        input.readFully(header.array(), 0, ZipEntry.ENDHDR)
        // The two disk numbers immediately following the signature must both be zero.
        require(header.word(0) == ZipEntry.ENDSIG && header.word(Int.SIZE_BYTES) == 0L)
        require(header.shortAt(ZipEntry.ENDTOT) == count && header.shortAt(ZipEntry.ENDSUB) == count)
        require(header.word(ZipEntry.ENDOFF) == offset && header.word(ZipEntry.ENDSIZ) == length)
        input.readFully(buffer, 0, header.shortAt(ZipEntry.ENDCOM))
        return input.read() == -1
    }
}

private fun ByteBuffer.shortAt(index: Int): Int = getShort(index).toUShort().toInt()

private fun ByteBuffer.word(index: Int): Long = getInt(index).toUInt().toLong()
