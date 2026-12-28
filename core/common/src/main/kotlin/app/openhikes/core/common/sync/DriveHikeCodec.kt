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

    fun decode(id: String, bytes: ByteArray): DriveHike = read(id, bytes).first

    private fun read(id: String, bytes: ByteArray): Pair<DriveHike, Long> {
        val limit = limits.maxHikeRecordBytes
        require(bytes.size <= limit)
        val decoded = GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
            val input = LimitedInput(gzip, limit)
            Json.decodeFromStream<DriveHike>(input) to (limit - input.left)
        }
        validate(decoded.first, id)
        return decoded
    }

    private class Head(val clock: Map<String, Long>, val digest: String, val size: Long, var record: DriveHike?)

    /**
     * The last file listed can supersede every earlier sibling. Keep only the clocks and a
     * fingerprint for overflow records until the entire listing has been examined. Re-read
     * only an evicted head that is still needed, checking the immutable file on the way.
     */
    inner class Reader(
        private val id: String,
        private val local: DriveHike? = null,
        private val observe: ((DriveVersion) -> Unit)? = null
    ) {
        private val heads = linkedMapOf<DriveFile, Head>()
        private val budget = limits.maxHikeRecordBytes * 2

        fun add(file: DriveFile, bytes: ByteArray) {
            val (record, size) = read(id, bytes)
            val version = record.version
            // A portable receipt can identify a surviving write inside a join, even
            // one a later file supersedes. Only recovery needs to reopen those writes.
            if (observe != null) {
                observe(version.copy(branches = emptyList()))
                if (version.branches.isNotEmpty()) record.sources().forEach { observe(it.version) }
            }
            val clock = version.clock
            if (local?.version?.succeeds(version) == true || heads.values.any { it.clock.succeeds(clock) }) return
            val digest = version.fingerprint()
            if (heads.values.any { it.digest == digest }) return
            heads.entries.removeAll { clock.succeeds(it.value.clock) }
            val retained = heads.values.sumOf { if (it.record == null) 0L else it.size }
            heads[file] = when {
                version == local?.version -> Head(clock, digest, 0L, local)
                retained + size <= budget -> Head(clock, digest, size, record)
                else -> Head(clock, digest, size, null)
            }
        }

        fun missing(): List<DriveFile> {
            if (heads.values.sumOf { it.size } > budget) throw IOException("Concurrent Drive hikes too large")
            return heads.filterValues { it.record == null }.keys.toList()
        }

        fun restore(file: DriveFile, bytes: ByteArray) {
            require(file in missing())
            val head = heads.getValue(file)
            val (record, size) = read(id, bytes)
            require(size == head.size && record.version.fingerprint() == head.digest)
            head.record = record
        }

        fun records(): Map<DriveFile, DriveHike> = heads.mapValues { checkNotNull(it.value.record) }
    }

    private fun validate(record: DriveHike, id: String) {
        require(record.format == DriveHike.FORMAT && record.id == id && LibraryArchiveSanitizer.isSafeId(id))
        val version = record.version
        require((version.branchDigest == null) == version.branches.isEmpty())
        require(version.branches.size <= version.clock.size)
        validateClock(version)
        val hike = record.hike
        if (hike == null) {
            require(version.branches.isEmpty())
            require(version.parts.isEmpty() && version.places.isEmpty() && version.retired.isEmpty())
        } else {
            require(hike.id == id && sanitized(hike) == hike)
            require(version.parts.mapValues { it.value.digest } == hike.fingerprints())
            validatePlaces(hike, version)
            if (version.branches.isNotEmpty()) validateBranches(record)
        }
    }

    private fun validateClock(version: DriveVersion) {
        require(version.clock.size in 1..DriveHike.MAX_WRITERS)
        require(version.clock.all { (key, counter) -> LibraryArchiveSanitizer.isSafeId(key) && counter in 1..MAX_TICK })
        require(version.parts.values.all { it.order in 1..version.clock.values.sum() })
        require(version.retired.size < version.clock.size && version.clock.keys.containsAll(version.retired))
    }

    private fun validateBranches(record: DriveHike) {
        val version = record.version
        val lines = mutableMapOf<String, ArchivedHike>()
        for (branch in version.branches) {
            require(version.clock.succeeds(branch.clock))
            branch.walks?.let { require(it.size <= limits.maxWalksPerHike && uniqueIds(it)) }
            require(branch.places == null || branch.places.size <= limits.maxPlacesPerHike)
            val source = branch.expand(record, lines)
            val hike = requireNotNull(source.hike)
            validateClock(source.version)
            validatePlaces(hike, source.version)
            // The common line was already checked. Never re-scan a long route per writer.
            val fields = if (branch.line != null) {
                hike
            } else {
                hike.copy(
                    route = emptyList(),
                    originalRoute = emptyList(),
                    rawRoute = emptyList(),
                    rawRoutePointCount = null,
                    routeEdit = null
                )
            }
            require(fields.id == record.id && sanitized(fields) == fields)
        }
        // A branch must be a surviving write and account for the exact published view.
        // Rebuilding also rejects hidden fields, duplicates and a mismatched receipt.
        require(
            version.clock.all { (writer, tick) ->
                writer in version.retired || version.branches.any { it.clock[writer] == tick }
            }
        )
        require(DriveHike.mergeConcurrent(listOf(record)) == record)
    }

    private fun validatePlaces(hike: ArchivedHike, version: DriveVersion) {
        require(version.places.size == hike.places.size)
        // The checkpoint may include concurrent place notes, so count UTF-8 bytes.
        require(version.checkpoint().encodeToByteArray().size <= MAX_VERSION_BYTES)
        for (place in hike.places) {
            val digest = place.digest()
            val mark = requireNotNull(version.places[digest])
            require(mark.writer !in mark.others)
            val writers = mutableSetOf<String>()
            fun valid(writes: Map<String, Long>) = writes.isNotEmpty() &&
                writes.all { (writer, tick) ->
                    writers.add(writer) && tick in 1..(version.clock[writer] ?: 0L)
                }
            require(valid(mark.writes()))
            var previous = digest
            for (other in mark.alternatives) {
                require(other.place.id == place.id && valid(other.writes))
                require(other.place == LibraryArchiveSanitizer.sanitizePlace(other.place))
                val next = other.place.digest()
                require(next < previous)
                previous = next
            }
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
