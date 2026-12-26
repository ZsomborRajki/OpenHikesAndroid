package app.openhikes.core.common.sync

import app.openhikes.core.common.HikeTitleWords
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveSanitizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/**
 * A strict, compressed, single-hike format. Omit default fields so even empty photo fields are
 * absent. A null hike is required for a deletion, never inferred from an absent or invalid field.
 * Bound compressed and expanded bytes, then apply the library's route, title and item bounds.
 */
@OptIn(ExperimentalSerializationApi::class)
class DriveHikeCodec(
    private val words: HikeTitleWords,
    private val limits: LibraryArchiveLimits = LibraryArchiveLimits()
) {
    fun encode(record: DriveHike): ByteArray {
        validate(record, record.id)
        val buffer = ByteArrayOutputStream()
        GZIPOutputStream(LimitedOutput(buffer, limits.maxHikeRecordBytes)).use { gzip ->
            Json.encodeToStream(record, LimitedOutput(gzip, limits.maxHikeRecordBytes))
        }
        return buffer.toByteArray()
    }

    fun decode(id: String, bytes: ByteArray): DriveHike = Reader(id).decode(bytes)

    /**
     * Allow any pair of valid siblings. Only concurrent heads count against retained memory,
     * so a chain of replacements left behind by failed uploads costs one head and one read.
     * Callers drop records no longer in [Reader.heads] before decoding the next file.
     */
    inner class Reader(private val id: String) {
        private val sizes = mutableMapOf<DriveVersion, Long>()
        val heads: Set<DriveVersion> get() = sizes.keys

        fun decode(bytes: ByteArray): DriveHike {
            require(bytes.size <= limits.maxHikeRecordBytes)
            val limit = limits.maxHikeRecordBytes
            val (record, size) = GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
                val input = LimitedInput(gzip, limit)
                Json.decodeFromStream<DriveHike>(input) to (limit - input.left)
            }
            validate(record, id)
            val version = record.version
            if (sizes.keys.none { it.succeeds(version) }) {
                sizes.keys.removeAll { version.succeeds(it) }
                sizes[version] = size
                if (sizes.values.sum() > limit * 2) throw IOException("Concurrent Drive hikes too large")
            }
            return record
        }
    }

    private fun validate(record: DriveHike, id: String) {
        require(record.format == DriveHike.FORMAT && record.id == id && LibraryArchiveSanitizer.isSafeId(id))
        val version = record.version
        require(version.clock.size in 1..MAX_WRITERS)
        require(version.clock.all { (key, counter) -> LibraryArchiveSanitizer.isSafeId(key) && counter in 1..MAX_TICK })
        require(version.parts.values.all { it.order in 1..version.clock.values.sum() })
        val hike = record.hike
        if (hike == null) {
            require(version.parts.isEmpty() && version.places.isEmpty())
        } else {
            require(hike.id == id && sanitized(hike) == hike)
            require(version.parts.mapValues { it.value.digest } == hike.fingerprints())
            require(version.places.size == hike.places.size)
            require(hike.places.all { it.digest() in version.places })
            require(version.places.values.all { it.tick in 1..(version.clock[it.writer] ?: 0L) })
            // Keep each Room checkpoint below Android's cursor window even with long writer IDs.
            require(version.encode().length <= MAX_VERSION_BYTES)
        }
    }

    /** Refuse lossy repairs during sync. A future reader might be able to keep the missing data. */
    fun sanitized(hike: ArchivedHike): ArchivedHike {
        require(hike.photos.isEmpty() && hike.pendingCommunityPhotos.isEmpty() && !hike.commonsPhotosAsked)
        require(uniqueIds(hike.places.map { it.id }) && uniqueIds(hike.walks.map { it.id }))
        val safe = requireNotNull(LibraryArchiveSanitizer.sanitize(hike, limits, words))
        require(safe.places.size == hike.places.size && safe.routeEdit == hike.routeEdit)
        return safe
    }

    private fun uniqueIds(ids: List<String>): Boolean =
        ids.all(LibraryArchiveSanitizer::isSafeId) && ids.toSet().size == ids.size

    private companion object {
        const val MAX_VERSION_BYTES = 1_800_000
        const val MAX_WRITERS = 256
        const val MAX_TICK = 1_000_000_000L
    }
}

private class LimitedInput(input: GZIPInputStream, var left: Long) : FilterInputStream(input) {
    override fun read(): Int = super.read().also { if (it >= 0) consume(1) }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
        super.read(bytes, offset, minOf(length.toLong(), left + 1).toInt()).also { if (it > 0) consume(it) }

    private fun consume(count: Int) {
        left -= count
        if (left < 0L) throw IOException("Drive hike too large")
    }
}

private class LimitedOutput(output: java.io.OutputStream, private var left: Long) : FilterOutputStream(output) {
    override fun write(value: Int) {
        consume(1)
        out.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        consume(length)
        out.write(bytes, offset, length)
    }

    private fun consume(count: Int) {
        left -= count
        if (left < 0L) throw IOException("Drive hike too large")
    }
}
