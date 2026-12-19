package app.openhikes.core.data

import android.annotation.SuppressLint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileClaimDecision
import app.openhikes.core.model.KeptTileClaims
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileRefusal
import app.openhikes.core.model.KeptTileRules
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.KeptTileUsage
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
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
 * - `refused/<hike>.refused` is a log of what its map's allowance refused one hike, which read
 *   from the top gives exactly what the hike is missing: `R <source> <z> <x> <y> <bytes>` when a
 *   tile is refused (again, at a new size), and `S <source> <z> <x> <y>` once the hike keeps it.
 *   Each record ends in a checksum of the rest of it, so one a crash cut short is dropped and
 *   cannot merge with the record after it, which starts on a line of its own. The file is written
 *   whole when the hike's line is edited and when [load] finds anything to drop, deleted when the
 *   hike has nothing missing left, and a file that could not be brought up to date is deleted:
 *   a refusal forgotten only makes the hike say less, a stale one would make it say something
 *   false. A hike never holds more refusals than its claims leave room for under the tile cap,
 *   which would refuse the rest whatever the allowance.
 *
 * A crash between two of those steps leaves at worst a tile no claim names, or a claim line whose
 * tile never landed. [load] sweeps both: a claim without its tile is skipped, and a tile no claim
 * names is deleted. The store never compares claims or refusals with the hike library itself, so a
 * launch that could not open the library leaves every kept tile, and every refusal, alone.
 *
 * What a hike let go of this launch is remembered in memory only: a deleted hike cannot come back
 * in the same launch except through [readmit], and offers queued before the release die with the
 * process.
 */
@Suppress("TooManyFunctions") // One function per step of keeping, releasing and reading back a tile.
class FileKeptTileStore(
    private val root: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val freeBytes: (File) -> Long = ::usableBytes,
    private val tileCap: Int = KeptTileRules.TILE_CAP_PER_HIKE,
    private val quotaLimit: (KeptTileQuota) -> Long = { it.byteLimit }
) : KeptTileStore {
    private val mutex = Mutex()
    private val claims = KeptTileClaims(tileCap)

    /** Every kept tile and its size; read without the lock by [isKept], so concurrent. */
    private val sizes = ConcurrentHashMap<KeptTileKey, Long>()

    /** Per hike, the tiles its allowance refused and it has not kept since, each with its size. */
    private val refused = HashMap<HikeId, LinkedHashMap<KeptTileKey, Long>>()
    private val released: MutableSet<HikeId> = ConcurrentHashMap.newKeySet()
    private val fences = ConcurrentHashMap<HikeId, KeptTileCorridor>()
    private val bytesBySource = HashMap<KeptTileSource, Long>()
    private val bytesByHike = HashMap<HikeId, Long>()
    private var isLoaded = false
    private val usageState = MutableStateFlow(KeptTileUsage())

    override val usage: StateFlow<KeptTileUsage> = usageState.asStateFlow()

    private val tilesDir: File
        get() = File(root, TILES_DIR)

    private val claimsDir: File
        get() = File(root, CLAIMS_DIR)

    private val refusedDir: File
        get() = File(root, REFUSED_DIR)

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

    override fun isKept(key: KeptTileKey): Boolean = sizes.containsKey(key)

    override suspend fun keep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?): KeepTileOutcome = when {
        !key.isValid || !key.source.keeps(key.z) -> KeepTileOutcome.NOT_KEPT_AT_THIS_ZOOM
        claimFileOf(hikeId) == null -> KeepTileOutcome.FAILED
        else -> withLoaded {
            // Checked under the lock, so an offer queued behind a release sees it.
            if (hikeId in released || fences[hikeId]?.contains(key) == false) {
                KeepTileOutcome.REFUSED_RELEASED
            } else {
                when (claims.decide(hikeId, key)) {
                    KeptTileClaimDecision.ALREADY_CLAIMED -> KeepTileOutcome.ALREADY_KEPT
                    KeptTileClaimDecision.REFUSED_AT_CAP -> KeepTileOutcome.REFUSED_AT_CAP
                    KeptTileClaimDecision.SHARES_KEPT_TILE -> appendClaim(hikeId, key, wroteTile = false)
                    KeptTileClaimDecision.NEEDS_BYTES -> keepNewTile(hikeId, key, bytes)
                }
            }
        }
    }

    override suspend fun refresh(key: KeptTileKey, bytes: ByteArray) {
        if (!key.isValid || bytes.isEmpty() || !isKept(key)) return
        withLoaded {
            if (sizes.containsKey(key) && !holdsSameBytes(key, bytes) && !replaceStoredBytes(key, bytes)) {
                if (key.source.keptOnlyUntilFresh) dropTile(key)
            }
        }
    }

    override fun hasReleased(hikeId: HikeId): Boolean = hikeId in released

    override fun readmit(hikeId: HikeId) {
        released -= hikeId
        fences -= hikeId
    }

    override suspend fun releaseHike(hikeId: HikeId): Result<Unit> = withLoaded {
        released += hikeId
        fences -= hikeId
        val file = claimFileOf(hikeId) ?: return@withLoaded Result.success(Unit)
        // The refusals go first: a hike whose tiles were deleted must not go on saying some are missing.
        val refusalsGone = forgetRefusals(hikeId)
        if (!refusalsGone || file.exists() && !file.delete()) {
            publish()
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
        // Whatever was queued for the old line before this, outside the new one, is refused from now.
        if (hikeId !in released) fences[hikeId] = corridor
        // What was refused away from the new line is no longer missing from around the hike.
        forgetRefusalsOutside(hikeId, corridor)
        val refusals = rewriteRefusals(hikeId)
        val held = claims.claimsOf(hikeId)
        val leaving = held.filterTo(LinkedHashSet()) { !corridor.contains(it) }
        val rewritten = if (leaving.isEmpty()) Result.success(Unit) else rewriteClaimFile(hikeId, held - leaving)
        if (leaving.isNotEmpty() && rewritten.isSuccess) {
            val orphaned = claims.releaseWhere(hikeId) { it in leaving }
            forgetHikeBytes(hikeId, leaving)
            deleteTiles(orphaned)
        }
        publish()
        if (rewritten.isFailure) rewritten else refusals
    }

    override suspend fun clear(): Result<Unit> = withLoaded {
        val claimsCleared = claimsDir.deleteRecursively()
        val refusalsCleared = refusedDir.deleteRecursively()
        val tilesCleared = tilesDir.deleteRecursively()
        claims.clear()
        refused.clear()
        sizes.clear()
        bytesBySource.clear()
        bytesByHike.clear()
        val cleared = claimsCleared && refusalsCleared && tilesCleared
        // What could not be deleted is read back, so the amount shown is what is really left.
        if (!cleared) readFromDisk()
        publish()
        if (cleared) {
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
        return when {
            quota != null && bytesUnder(quota) + bytes.size > quotaLimit(quota) -> {
                noteRefusal(hikeId, key, bytes.size.toLong())
                KeepTileOutcome.REFUSED_BY_QUOTA
            }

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
            settleRefusal(hikeId, key)
            publish()
            KeepTileOutcome.KEPT
        } catch (_: IOException) {
            if (wroteTile) deleteTiles(setOf(key))
            KeepTileOutcome.FAILED
        }
    }

    /**
     * Writes a newer copy of a kept tile over the older one, within the free-space reserve and the
     * provider's quota like any new tile; `false` when it could not, the older copy then staying.
     */
    private fun replaceStoredBytes(key: KeptTileKey, bytes: ByteArray): Boolean {
        val previous = sizes[key]
        val delta = bytes.size - (previous ?: 0L)
        val quota = key.source.quota
        val withinQuota = delta <= 0 || quota == null || bytesUnder(quota) + delta <= quotaLimit(quota)
        val hasRoom = delta <= 0 || freeBytesOrZero() - delta >= KeptTileRules.FREE_SPACE_RESERVE_BYTES
        val replaced = previous != null && withinQuota && hasRoom && wroteWhole(tileFile(key), bytes)
        if (replaced) {
            sizes[key] = bytes.size.toLong()
            bytesBySource.merge(key.source, delta, Long::plus)
            claims.claimants(key).forEach { hike -> bytesByHike.merge(hike, delta, Long::plus) }
            publish()
        }
        return replaced
    }

    private fun holdsSameBytes(key: KeptTileKey, bytes: ByteArray): Boolean = sizes[key] == bytes.size.toLong() &&
        try {
            tileFile(key).readBytes().contentEquals(bytes)
        } catch (_: IOException) {
            false
        }

    /**
     * Deletes a kept tile with every claim on it, for one whose provider allows keeping it only
     * until a fresh copy comes and the fresh copy could not be kept. A hike whose claims could not
     * be rewritten keeps its claim, and so the tile, until the next fresh copy tries again.
     */
    private fun dropTile(key: KeptTileKey) {
        val orphaned = LinkedHashSet<KeptTileKey>()
        for (hikeId in claims.claimants(key)) {
            if (rewriteClaimFile(hikeId, claims.claimsOf(hikeId) - key).isSuccess) {
                orphaned += claims.releaseWhere(hikeId) { it == key }
                forgetHikeBytes(hikeId, setOf(key))
            }
        }
        deleteTiles(orphaned)
        publish()
    }

    /** Writes [hikeId]'s claims as [staying], deleting its claim file when nothing stays. */
    private fun rewriteClaimFile(hikeId: HikeId, staying: Set<KeptTileKey>): Result<Unit> =
        rewriteLines(claimFileOf(hikeId), staying.map(::claimLine))

    /** Writes [lines] whole over [file], deleting it when there are none. */
    private fun rewriteLines(file: File?, lines: List<String>): Result<Unit> = runCatching {
        when {
            file == null -> Unit
            lines.isEmpty() -> if (file.exists() && !file.delete()) throw IOException("Could not delete ${file.name}")
            else -> writeWhole(file, lines.joinToString(separator = "").toByteArray())
        }
    }

    /**
     * Remembers that [hikeId]'s allowance refused [key] at [size], so the hike can say part of its
     * map is not saved and whether there is room for it now. A tile refused again at another size
     * is remembered at the new one. Never more tiles than its claims leave room for under the tile
     * cap: past that, a tile would be refused at the cap whatever the allowance. A record that could
     * not be written still counts until the app starts again.
     */
    private fun noteRefusal(hikeId: HikeId, key: KeptTileKey, size: Long) {
        val held = refused[hikeId].orEmpty()
        val known = held[key]
        val file = refusedFileOf(hikeId)
        val overCap = known == null && claims.claimCount(hikeId) + held.size >= tileCap
        if (file == null || known == size || overCap) return
        // Not written: counted all the same, as it is missing from around the hike either way.
        appendRecord(file, refusalRecord(key, size))
        refused.getOrPut(hikeId) { LinkedHashMap() }[key] = size
        publish()
    }

    /**
     * [hikeId] kept [key] after all, so it is no longer missing from around the hike: a settling
     * record says so, or the file goes with the hike's last refusal. When neither could be written
     * the file is written whole, or deleted, so it never brings the refusal back.
     */
    private fun settleRefusal(hikeId: HikeId, key: KeptTileKey) {
        val held = refused[hikeId]
        val file = refusedFileOf(hikeId)
        if (held?.remove(key) == null || file == null) return
        if (held.isEmpty()) refused -= hikeId
        when {
            held.isEmpty() && (!file.exists() || file.delete()) -> Unit
            !appendRecord(file, settledRecord(key)) -> rewriteRefusals(hikeId)
        }
    }

    /** Forgets every refusal of [hikeId]; `false` when its file would not go, and then nothing is forgotten. */
    private fun forgetRefusals(hikeId: HikeId): Boolean {
        val file = refusedFileOf(hikeId)
        val gone = file == null || !file.exists() || file.delete()
        if (gone) refused -= hikeId
        return gone
    }

    /** Forgets [hikeId]'s refusals outside [corridor], its edited line's: that ground is no longer around the hike. */
    private fun forgetRefusalsOutside(hikeId: HikeId, corridor: KeptTileCorridor) {
        val held = refused[hikeId] ?: return
        held.keys.retainAll { corridor.contains(it) }
        if (held.isEmpty()) refused -= hikeId
    }

    /**
     * Writes [hikeId]'s refusal file whole from what is remembered, or deletes it when nothing is.
     * A file that cannot be written is deleted, so it never says more than is true.
     */
    private fun rewriteRefusals(hikeId: HikeId): Result<Unit> {
        val file = refusedFileOf(hikeId) ?: return Result.success(Unit)
        val records = refused[hikeId].orEmpty().map { (key, size) -> refusalRecord(key, size) }
        val written = rewriteLines(file, records)
        if (written.isFailure) file.delete()
        return written
    }

    /**
     * Appends [record] to [file], synced; `false` when it could not. A record a crash cut short is
     * first closed off with a line break, so it stays a line of its own that its checksum drops.
     */
    private fun appendRecord(file: File, record: String): Boolean = try {
        file.parentFile?.mkdirs()
        val cutShort = file.length() > 0L &&
            RandomAccessFile(file, "r").use { tail ->
                tail.seek(tail.length() - 1L)
                tail.read() != LINE_BREAK.code
            }
        FileOutputStream(file, true).use { out ->
            if (cutShort) out.write(LINE_BREAK.code)
            out.write(record.toByteArray())
            out.fd.sync()
        }
        true
    } catch (_: IOException) {
        false
    }

    /**
     * Per hike and allowance, what is missing and how much of it the room left now would hold. Only
     * as many refusals count as the hike's claims leave room for under the tile cap now: claims made
     * since a tile was refused can leave the cap with room for fewer than were noted, and the rest
     * would be refused at the cap whatever the allowance.
     */
    private fun refusals(): Map<HikeId, Map<KeptTileQuota, KeptTileRefusal>> = refused
        .mapValues { (hikeId, held) ->
            held.entries
                .take((tileCap - claims.claimCount(hikeId)).coerceAtLeast(0))
                .mapNotNull { entry -> entry.key.source.quota?.let { it to entry } }
                .groupBy(keySelector = { it.first }, valueTransform = { it.second })
                .mapValues { (quota, missing) -> refusalOf(hikeId, quota, missing) }
        }
        .filterValues { it.isNotEmpty() }

    private fun refusalOf(
        hikeId: HikeId,
        quota: KeptTileQuota,
        missing: List<Map.Entry<KeptTileKey, Long>>
    ): KeptTileRefusal {
        val used = bytesUnder(quota)
        val ownBytes = claims.claimsOf(hikeId).filter { it.source.quota == quota }.sumOf { sizes[it] ?: 0L }
        return KeptTileRefusal.of(
            missing = missing.associate { it.key to it.value },
            roomBytes = quotaLimit(quota) - used,
            isOnDevice = sizes::containsKey,
            othersHoldTiles = used > ownBytes
        )
    }

    private fun bytesUnder(quota: KeptTileQuota): Long =
        bytesBySource.entries.filter { it.key.quota == quota }.sumOf { it.value }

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
        // After the claims, so a tile a hike kept since it was refused it is no longer missing.
        refusedDir.listFiles().orEmpty().forEach(::readRefusalFile)
    }

    /**
     * One hike's refusals, as [readClaimFile] reads its claims: a file no hike can be read from is
     * deleted, one that cannot be read now is left for the next launch. Its records are replayed in
     * order and what they leave is checked against the hike's claims as they are now; when that is
     * not exactly what the file says, the file is written whole to match.
     */
    private fun readRefusalFile(file: File) {
        val hikeId = hikeIdOf(file, REFUSED_SUFFIX)
        val text = if (hikeId == null) null else readTextOrNull(file)
        when {
            hikeId == null -> file.delete()
            text == null -> Unit
            else -> {
                val replayed = LinkedHashMap<KeptTileKey, Long>()
                text.split(LINE_BREAK).mapNotNull(::parseRecord).forEach { (key, size) ->
                    if (size == null) replayed -= key else replayed[key] = size
                }
                replayed.forEach { (key, size) -> restoreRefusal(hikeId, key, size) }
                val restored = refused[hikeId].orEmpty().map { (key, size) -> refusalRecord(key, size) }
                if (restored.joinToString(separator = "") != text) rewriteRefusals(hikeId)
            }
        }
    }

    private fun readTextOrNull(file: File): String? = try {
        file.readText()
    } catch (_: IOException) {
        null
    }

    /**
     * A refusal read back from disk, skipped when the hike keeps the tile now, when its map has no
     * allowance any more, and past what the hike's claims leave room for under the tile cap.
     */
    private fun restoreRefusal(hikeId: HikeId, key: KeptTileKey, size: Long) {
        val held = refused[hikeId].orEmpty()
        val keptNow = claims.decide(hikeId, key) == KeptTileClaimDecision.ALREADY_CLAIMED
        val fits = claims.claimCount(hikeId) + held.size < tileCap
        if (key.source.quota != null && !keptNow && fits) {
            refused.getOrPut(hikeId) { LinkedHashMap() }[key] = size
        }
    }

    /**
     * One hike's claims. A file no hike can be read from (a crash's temporary file, a name that
     * does not decode) is deleted; one that cannot be read now is left for the next launch.
     */
    private fun readClaimFile(file: File) {
        val hikeId = hikeIdOf(file, CLAIMS_SUFFIX)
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
            isMeasured = true,
            refusedByHike = refusals()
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

    private fun claimFileOf(hikeId: HikeId): File? = hikeFileOf(claimsDir, hikeId, CLAIMS_SUFFIX)

    private fun refusedFileOf(hikeId: HikeId): File? = hikeFileOf(refusedDir, hikeId, REFUSED_SUFFIX)

    /** [hikeId]'s file in [directory], named by its id in hex, or `null` for an id too long to name a file. */
    private fun hikeFileOf(directory: File, hikeId: HikeId, suffix: String): File? {
        val encoded = hikeId.value.toByteArray(Charsets.UTF_8)
            .joinToString(separator = "") { "%02x".format(Locale.ROOT, it) }
        return if (encoded.length > MAX_ENCODED_HIKE_LENGTH) null else File(directory, encoded + suffix)
    }

    /** The hike a file named by [hikeFileOf] belongs to, or `null` for any other file. */
    private fun hikeIdOf(file: File, suffix: String): HikeId? =
        file.name.takeIf { it.endsWith(suffix) }?.let { hikeIdOf(it.removeSuffix(suffix)) }

    private fun hikeIdOf(encoded: String): HikeId? {
        val pairs = if (encoded.length % 2 == 0) encoded.chunked(2) else emptyList()
        val bytes = pairs.mapNotNull { it.toIntOrNull(HEX_RADIX)?.toByte() }
        val decoded = bytes.toByteArray().toString(Charsets.UTF_8)
        return if (pairs.isNotEmpty() && bytes.size == pairs.size && decoded.isNotBlank()) HikeId(decoded) else null
    }

    private fun claimLine(key: KeptTileKey): String = "${key.source.storageName} ${key.z} ${key.x} ${key.y}\n"

    private fun parseClaimLine(line: String): KeptTileKey? = keyOf(line.trim().split(' '))

    private fun refusalRecord(key: KeptTileKey, size: Long): String =
        sealed("$REFUSED_MARK ${key.source.storageName} ${key.z} ${key.x} ${key.y} $size")

    private fun settledRecord(key: KeptTileKey): String =
        sealed("$SETTLED_MARK ${key.source.storageName} ${key.z} ${key.x} ${key.y}")

    /** [body] with its checksum, as a line. */
    private fun sealed(body: String): String = "$body ${checksumOf(body)}$LINE_BREAK"

    private fun checksumOf(body: String): String {
        val crc = CRC32().apply { update(body.toByteArray(Charsets.UTF_8)) }
        return "%08x".format(Locale.ROOT, crc.value)
    }

    /**
     * A refusal record: the tile and its size, or the tile and `null` for one the hike kept since.
     * `null` for a line that is not a whole record with its checksum, as a crash can leave the last.
     */
    private fun parseRecord(line: String): Pair<KeptTileKey, Long?>? {
        val body = line.substringBeforeLast(' ', missingDelimiterValue = "")
        val checksum = line.substringAfterLast(' ')
        if (checksum.length != CHECKSUM_LENGTH || checksum != checksumOf(body)) return null
        val fields = body.split(' ')
        val key = keyOf(fields.drop(1).take(CLAIM_FIELDS))
        return when {
            key == null -> null
            fields.first() == SETTLED_MARK && fields.size == CLAIM_FIELDS + 1 -> key to null
            fields.first() == REFUSED_MARK && fields.size == CLAIM_FIELDS + 2 ->
                fields.last().toLongOrNull()?.takeIf { it > 0L }?.let { key to it }
            else -> null
        }
    }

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
        private const val REFUSED_DIR = "refused"
        private const val TILE_SUFFIX = ".tile"
        private const val CLAIMS_SUFFIX = ".claims"
        private const val REFUSED_SUFFIX = ".refused"
        private const val TEMPORARY_SUFFIX = ".tmp"
        private const val REFUSED_MARK = "R"
        private const val SETTLED_MARK = "S"
        private const val CHECKSUM_LENGTH = 8
        private const val LINE_BREAK = '\n'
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
