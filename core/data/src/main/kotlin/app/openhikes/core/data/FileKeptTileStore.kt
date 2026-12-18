package app.openhikes.core.data

import android.annotation.SuppressLint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileClaimDecision
import app.openhikes.core.model.KeptTileClaims
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileRules
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.KeptTileUsage
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [KeptTileStore] in plain files under [root], which production puts in `noBackupFilesDir`: out of
 * Auto Backup and device-to-device transfer, as the backup rules exclude every file the app has.
 *
 * - `tiles/<source>/<z>/<x>/<y>.tile` holds each kept tile once, written to a temporary file and
 *   renamed into place, so a tile file is always whole.
 * - `claims/<hike>.claims` lists, a line per tile, what one hike claims (`<source> <z> <x> <y>`).
 *   A claim is appended only after its tile landed; a claim file that changes otherwise is written
 *   whole beside it and renamed over it.
 *
 * A crash between two of those steps leaves at worst a tile no claim names, or a claim line whose
 * tile never landed. [load] sweeps both: a claim without its tile is skipped, and a tile no claim
 * names is deleted. Claims are never compared with the hike library, so a launch that could not
 * open the library leaves every kept tile alone.
 */
@Suppress("TooManyFunctions") // One function per step of keeping, releasing and reading back a tile.
class FileKeptTileStore(
    private val root: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val freeBytes: (File) -> Long = ::usableBytes,
    tileCap: Int = KeptTileRules.TILE_CAP_PER_HIKE,
    private val quotaLimit: (KeptTileQuota) -> Long = { it.byteLimit }
) : KeptTileStore {
    private val mutex = Mutex()
    private val claims = KeptTileClaims(tileCap)
    private val sizes = HashMap<KeptTileKey, Long>()
    private val bytesBySource = HashMap<KeptTileSource, Long>()
    private val bytesByHike = HashMap<HikeId, Long>()
    private var isLoaded = false
    private val usageState = MutableStateFlow(KeptTileUsage())

    override val usage: StateFlow<KeptTileUsage> = usageState.asStateFlow()

    private val tilesDir: File
        get() = File(root, TILES_DIR)

    private val claimsDir: File
        get() = File(root, CLAIMS_DIR)

    override suspend fun load() {
        withLoaded { }
    }

    override suspend fun read(key: KeptTileKey): ByteArray? = withContext(ioDispatcher) {
        if (!key.isValid) return@withContext null
        val file = tileFile(key)
        try {
            if (file.isFile) file.readBytes().takeIf { it.isNotEmpty() } else null
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun keep(
        hikeId: HikeId,
        key: KeptTileKey,
        bytes: ByteArray?,
        replacesStoredBytes: Boolean
    ): KeepTileOutcome = when {
        !key.isValid || !key.source.keeps(key.z) -> KeepTileOutcome.NOT_KEPT_AT_THIS_ZOOM
        claimFileOf(hikeId) == null -> KeepTileOutcome.FAILED
        else -> withLoaded {
            when (claims.decide(hikeId, key)) {
                KeptTileClaimDecision.ALREADY_CLAIMED -> {
                    if (replacesStoredBytes && bytes != null && bytes.isNotEmpty()) replaceStoredBytes(key, bytes)
                    KeepTileOutcome.ALREADY_KEPT
                }

                KeptTileClaimDecision.REFUSED_AT_CAP -> KeepTileOutcome.REFUSED_AT_CAP
                KeptTileClaimDecision.SHARES_KEPT_TILE -> appendClaim(hikeId, key, wroteTile = false)
                KeptTileClaimDecision.NEEDS_BYTES -> keepNewTile(hikeId, key, bytes)
            }
        }
    }

    override suspend fun releaseHike(hikeId: HikeId): Result<Unit> = withLoaded {
        val file = claimFileOf(hikeId) ?: return@withLoaded Result.success(Unit)
        if (file.exists() && !file.delete()) {
            return@withLoaded Result.failure(IOException("Could not delete the kept-tile claims of ${hikeId.value}"))
        }
        val held = claims.claimsOf(hikeId)
        val orphaned = claims.release(hikeId)
        forgetHikeBytes(hikeId, held)
        deleteTiles(orphaned)
        publish()
        Result.success(Unit)
    }

    override suspend fun releaseOutside(hikeId: HikeId, corridor: KeptTileCorridor): Result<Unit> = withLoaded {
        val held = claims.claimsOf(hikeId)
        val leaving = held.filterTo(LinkedHashSet()) { !corridor.contains(it) }
        if (leaving.isEmpty()) return@withLoaded Result.success(Unit)
        val staying = held - leaving
        val file = claimFileOf(hikeId) ?: return@withLoaded Result.success(Unit)
        val rewritten = runCatching {
            if (staying.isEmpty()) {
                if (file.exists() && !file.delete()) throw IOException("Could not delete ${file.name}")
            } else {
                writeWhole(file, staying.joinToString(separator = "") { claimLine(it) }.toByteArray())
            }
        }
        if (rewritten.isFailure) return@withLoaded rewritten
        val orphaned = claims.releaseWhere(hikeId) { it in leaving }
        forgetHikeBytes(hikeId, leaving)
        deleteTiles(orphaned)
        publish()
        Result.success(Unit)
    }

    override suspend fun clear(): Result<Unit> = withLoaded {
        val claimsCleared = claimsDir.deleteRecursively()
        val tilesCleared = tilesDir.deleteRecursively()
        // Whatever could not be deleted is swept by the next launch's load, as nothing claims it.
        claims.clear()
        sizes.clear()
        bytesBySource.clear()
        bytesByHike.clear()
        publish()
        if (claimsCleared && tilesCleared) {
            Result.success(Unit)
        } else {
            Result.failure(IOException("Some kept tiles could not be deleted"))
        }
    }

    private suspend fun <T> withLoaded(block: () -> T): T = withContext(ioDispatcher) {
        mutex.withLock {
            if (!isLoaded) {
                readFromDisk()
                isLoaded = true
                publish()
            }
            block()
        }
    }

    private fun keepNewTile(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?): KeepTileOutcome {
        if (bytes == null || bytes.isEmpty()) return KeepTileOutcome.NEEDS_BYTES
        val quota = key.source.quota
        val quotaBytes = quota?.let { limit ->
            bytesBySource.entries.filter { it.key.quota == limit }.sumOf { it.value }
        }
        return when {
            quota != null && quotaBytes != null && quotaBytes + bytes.size > quotaLimit(quota) ->
                KeepTileOutcome.REFUSED_BY_QUOTA

            freeBytesOrZero() - bytes.size < KeptTileRules.FREE_SPACE_RESERVE_BYTES -> KeepTileOutcome.NO_ROOM
            else -> try {
                writeWhole(tileFile(key), bytes)
                sizes[key] = bytes.size.toLong()
                bytesBySource.merge(key.source, bytes.size.toLong(), Long::plus)
                appendClaim(hikeId, key, wroteTile = true)
            } catch (_: IOException) {
                KeepTileOutcome.FAILED
            }
        }
    }

    private fun appendClaim(hikeId: HikeId, key: KeptTileKey, wroteTile: Boolean): KeepTileOutcome {
        val file = claimFileOf(hikeId) ?: return KeepTileOutcome.FAILED
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use { out ->
                out.write(claimLine(key).toByteArray())
                out.fd.sync()
            }
            claims.claim(hikeId, key)
            bytesByHike.merge(hikeId, sizes[key] ?: 0L, Long::plus)
            publish()
            KeepTileOutcome.KEPT
        } catch (_: IOException) {
            if (wroteTile) deleteTiles(setOf(key))
            KeepTileOutcome.FAILED
        }
    }

    /** A newer copy of a kept tile; on no room or a failed write the older copy stays. */
    private fun replaceStoredBytes(key: KeptTileKey, bytes: ByteArray) {
        val previous = sizes[key] ?: return
        val delta = bytes.size - previous
        val hasRoom = delta <= 0 || freeBytesOrZero() - delta >= KeptTileRules.FREE_SPACE_RESERVE_BYTES
        if (hasRoom && wroteWhole(tileFile(key), bytes)) {
            sizes[key] = bytes.size.toLong()
            bytesBySource.merge(key.source, delta, Long::plus)
            claims.claimants(key).forEach { hike -> bytesByHike.merge(hike, delta, Long::plus) }
            publish()
        }
    }

    private fun wroteWhole(file: File, bytes: ByteArray): Boolean = try {
        writeWhole(file, bytes)
        true
    } catch (_: IOException) {
        false
    }

    private fun forgetHikeBytes(hikeId: HikeId, released: Set<KeptTileKey>) {
        val freed = released.sumOf { sizes[it] ?: 0L }
        val remaining = (bytesByHike[hikeId] ?: 0L) - freed
        if (remaining > 0L && claims.claimCount(hikeId) > 0) bytesByHike[hikeId] = remaining else bytesByHike -= hikeId
    }

    /** Deletes tiles no hike claims. One that will not go is swept by the next load. */
    private fun deleteTiles(keys: Set<KeptTileKey>) {
        for (key in keys) {
            tileFile(key).delete()
            val size = sizes.remove(key) ?: continue
            bytesBySource.merge(key.source, -size, Long::plus)
            if ((bytesBySource[key.source] ?: 0L) <= 0L) bytesBySource -= key.source
        }
    }

    private fun readFromDisk() {
        claimsDir.listFiles().orEmpty().forEach(::readClaimFile)
        sweepUnclaimedTiles()
    }

    /**
     * One hike's claims. A file no hike can be read from (a crash's temporary file, a name that
     * does not decode) is deleted; one that cannot be read now is left for the next launch.
     */
    private fun readClaimFile(file: File) {
        val hikeId = file.name.takeIf { it.endsWith(CLAIMS_SUFFIX) }?.let { hikeIdOf(it.removeSuffix(CLAIMS_SUFFIX)) }
        if (hikeId == null) {
            file.delete()
        } else {
            val lines = try {
                file.readLines()
            } catch (_: IOException) {
                emptyList()
            }
            lines.mapNotNull(::parseClaimLine).forEach { key -> restoreClaim(hikeId, key) }
        }
    }

    /** A claim read back from disk, skipped when its tile never landed. */
    private fun restoreClaim(hikeId: HikeId, key: KeptTileKey) {
        val size = sizes[key] ?: tileFile(key).takeIf { it.isFile }?.length()?.takeIf { it > 0L } ?: return
        if (sizes.put(key, size) == null) bytesBySource.merge(key.source, size, Long::plus)
        if (claims.decide(hikeId, key) != KeptTileClaimDecision.ALREADY_CLAIMED) {
            claims.claim(hikeId, key)
            bytesByHike.merge(hikeId, size, Long::plus)
        }
    }

    private fun sweepUnclaimedTiles() {
        tilesDir.walkBottomUp().forEach { file ->
            when {
                file == tilesDir -> Unit
                file.isDirectory -> if (file.list().isNullOrEmpty()) file.delete()
                else -> {
                    val key = keyOf(file)
                    if (key == null || !claims.isClaimed(key)) file.delete()
                }
            }
        }
    }

    private fun publish() {
        usageState.value = KeptTileUsage(
            totalBytes = sizes.values.sum(),
            tilesByHike = claims.hikes.associateWith { claims.claimCount(it) },
            bytesByHike = HashMap(bytesByHike),
            bytesBySource = HashMap(bytesBySource),
            isMeasured = true
        )
    }

    private fun freeBytesOrZero(): Long {
        root.mkdirs()
        return runCatching { freeBytes(root) }.getOrDefault(0L)
    }

    private fun tileFile(key: KeptTileKey): File =
        File(tilesDir, "${key.source.storageName}/${key.z}/${key.x}/${key.y}$TILE_SUFFIX")

    /** The tile a file under `tiles/` holds, or `null` for anything else found there. */
    private fun keyOf(file: File): KeptTileKey? {
        val parts = file.relativeTo(tilesDir).invariantSeparatorsPath.split('/')
        val isTileFile = parts.size == CLAIM_FIELDS && parts.last().endsWith(TILE_SUFFIX)
        return if (isTileFile) keyOf(parts.dropLast(1) + parts.last().removeSuffix(TILE_SUFFIX)) else null
    }

    /** A tile from its four fields, `<source> <z> <x> <y>`, or `null` when any does not parse. */
    private fun keyOf(fields: List<String>): KeptTileKey? {
        val source = fields.getOrNull(0)?.let(KeptTileSource::forStorageName)
        val numbers = fields.drop(1).mapNotNull(String::toIntOrNull)
        return if (fields.size == CLAIM_FIELDS && source != null && numbers.size == CLAIM_FIELDS - 1) {
            KeptTileKey(source, z = numbers[0], x = numbers[1], y = numbers[2]).takeIf { it.isValid }
        } else {
            null
        }
    }

    private fun claimFileOf(hikeId: HikeId): File? {
        val encoded = hikeId.value.toByteArray(Charsets.UTF_8)
            .joinToString(separator = "") { "%02x".format(Locale.ROOT, it) }
        return if (encoded.length > MAX_ENCODED_HIKE_LENGTH) null else File(claimsDir, encoded + CLAIMS_SUFFIX)
    }

    private fun hikeIdOf(encoded: String): HikeId? {
        val pairs = if (encoded.length % 2 == 0) encoded.chunked(2) else emptyList()
        val bytes = pairs.mapNotNull { it.toIntOrNull(HEX_RADIX)?.toByte() }
        val decoded = bytes.toByteArray().toString(Charsets.UTF_8)
        return if (pairs.isNotEmpty() && bytes.size == pairs.size && decoded.isNotBlank()) HikeId(decoded) else null
    }

    private fun claimLine(key: KeptTileKey): String = "${key.source.storageName} ${key.z} ${key.x} ${key.y}\n"

    private fun parseClaimLine(line: String): KeptTileKey? = keyOf(line.trim().split(' '))

    /** Writes [bytes] beside [file] and renames them over it, so [file] is never half written. */
    private fun writeWhole(file: File, bytes: ByteArray) {
        val parent = file.absoluteFile.parentFile
        parent?.mkdirs()
        // A folder that could not be made fails the write below, as the temporary file cannot open.
        val temporary = File(parent, file.name + TEMPORARY_SUFFIX)
        try {
            FileOutputStream(temporary).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!temporary.renameTo(file)) throw IOException("Could not move ${temporary.name} into place")
        } catch (failure: IOException) {
            temporary.delete()
            throw failure
        }
    }

    companion object {
        /** The folder in `noBackupFilesDir` production keeps tiles in. */
        const val DIRECTORY_NAME = "kept-map-tiles"
        private const val TILES_DIR = "tiles"
        private const val CLAIMS_DIR = "claims"
        private const val TILE_SUFFIX = ".tile"
        private const val CLAIMS_SUFFIX = ".claims"
        private const val TEMPORARY_SUFFIX = ".tmp"
        private const val CLAIM_FIELDS = 4
        private const val HEX_RADIX = 16
        private const val MAX_ENCODED_HIKE_LENGTH = 200
    }
}

/**
 * Free space as the reserve check sees it: what is free now, not what Android could free by
 * clearing other apps' caches. A kept tile is a convenience, never worth evicting another app's
 * data for, so the store neither asks for that space nor allocates it.
 */
@SuppressLint("UsableSpace")
private fun usableBytes(directory: File): Long = directory.usableSpace
