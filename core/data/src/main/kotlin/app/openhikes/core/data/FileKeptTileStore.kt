package app.openhikes.core.data

import android.annotation.SuppressLint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileClaimDecision
import app.openhikes.core.model.KeptTileClaims
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileRules
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.KeptTileUsage
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
 * names is deleted. The same sweep deletes, at the first load after an update, every file of a map
 * whose tiles are no longer kept ([KeptTileSource] no longer names it): the Stadia Maps and
 * Thunderforest tiles of earlier versions, under `tiles/stadia-outdoors`, `tiles/stamen-terrain` and
 * `tiles/thunderforest-outdoors`, with the claim lines naming them. The store never compares claims
 * with the hike library itself, so a launch that could not open the library leaves every kept tile
 * of the OpenHikes map alone, and the sweep needs nothing of the library.
 *
 * A claim file that cannot be read, or their folder, is not an empty one: the tiles it names are not
 * known, so no tile can be called unclaimed. Such a launch sweeps nothing, and a tile the last hike
 * known to claim it lets go of leaves [usage] but stays on disk, for the next launch that reads every
 * claim to sweep. The file is only appended to, never rewritten, and it goes when the hiker deletes
 * its hike or its tiles. If every claim is known after that, the sweep runs at once.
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
    tileCap: Int = KeptTileRules.TILE_CAP_PER_HIKE,
    private val readClaimLines: (File) -> List<String> = { it.readLines() }
) : KeptTileStore {
    private val mutex = Mutex()
    private val claims = KeptTileClaims(tileCap)

    /** Every kept tile and its size. */
    private val sizes = ConcurrentHashMap<KeptTileKey, Long>()
    private val released: MutableSet<HikeId> = ConcurrentHashMap.newKeySet()
    private val fences = ConcurrentHashMap<HikeId, KeptTileCorridor>()
    private val bytesBySource = HashMap<KeptTileSource, Long>()
    private val bytesByHike = HashMap<HikeId, Long>()

    /** Hikes whose claim file could not be read: what [claims] holds of theirs is not all of it. */
    private val unreadHikes = HashSet<HikeId>()

    /** Whether the folder of claim files could not be read, so any hike may claim any tile. */
    private var isClaimsFolderUnread = false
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

    override fun hasReleased(hikeId: HikeId): Boolean = hikeId in released

    override fun readmit(hikeId: HikeId) {
        released -= hikeId
        fences -= hikeId
    }

    override suspend fun releaseHike(hikeId: HikeId): Result<Unit> = withLoaded {
        released += hikeId
        fences -= hikeId
        val file = claimFileOf(hikeId) ?: return@withLoaded Result.success(Unit)
        if (file.exists() && !file.delete()) {
            return@withLoaded Result.failure(IOException("Could not delete the kept-tile claims of ${hikeId.value}"))
        }
        val held = claims.claimsOf(hikeId)
        val orphaned = claims.release(hikeId)
        forgetHikeBytes(hikeId, held)
        deleteTiles(orphaned)
        // Which tiles an unread file named is not known, only that no other hike claims them.
        if (unreadHikes.remove(hikeId)) sweepUnclaimedTiles()
        publish()
        Result.success(Unit)
    }

    override suspend fun releaseOutside(hikeId: HikeId, corridor: KeptTileCorridor): Result<Unit> = withLoaded {
        // Whatever was queued for the old line before this, outside the new one, is refused from now.
        if (hikeId !in released) fences[hikeId] = corridor
        // Rewriting a file that was not read would lose every claim in it.
        if (isUnread(hikeId)) {
            return@withLoaded Result.failure(IOException("The kept-tile claims of ${hikeId.value} were not read"))
        }
        val held = claims.claimsOf(hikeId)
        val leaving = held.filterTo(LinkedHashSet()) { !corridor.contains(it) }
        if (leaving.isEmpty()) return@withLoaded Result.success(Unit)
        val rewritten = rewriteClaimFile(hikeId, held - leaving)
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
        claims.clear()
        sizes.clear()
        bytesBySource.clear()
        bytesByHike.clear()
        unreadHikes.clear()
        isClaimsFolderUnread = false
        val cleared = claimsCleared && tilesCleared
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
        return when {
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
            appendLine(file, claimLine(key), isUnread(hikeId))
            claims.claim(hikeId, key)
            bytesByHike.merge(hikeId, sizes[key] ?: 0L, Long::plus)
            publish()
            KeepTileOutcome.KEPT
        } catch (_: IOException) {
            if (wroteTile) deleteTiles(setOf(key))
            KeepTileOutcome.FAILED
        }
    }

    /** A failed append can leave a partial line even after a successful load. */
    private fun appendLine(file: File, line: String, unread: Boolean) {
        if (unread) {
            // A write-only file can still take a new claim. Assume its last line was torn.
            FileOutputStream(file, true).use { out ->
                out.write("\n$line".toByteArray())
                out.fd.sync()
            }
        } else {
            RandomAccessFile(file, "rw").use { out ->
                val end = out.length()
                if (end > 0) out.seek(end - 1)
                val torn = end > 0 && out.read() != '\n'.code
                out.write((if (torn) "\n$line" else line).toByteArray())
                out.fd.sync()
            }
        }
    }

    /** Writes [hikeId]'s claims as [staying], deleting its claim file when nothing stays. */
    private fun rewriteClaimFile(hikeId: HikeId, staying: Set<KeptTileKey>): Result<Unit> {
        val file = claimFileOf(hikeId) ?: return Result.success(Unit)
        return runCatching {
            if (staying.isEmpty()) {
                if (file.exists() && !file.delete()) throw IOException("Could not delete ${file.name}")
            } else {
                writeWhole(file, staying.joinToString(separator = "") { claimLine(it) }.toByteArray())
            }
        }
    }

    private fun forgetHikeBytes(hikeId: HikeId, released: Set<KeptTileKey>) {
        val freed = released.sumOf { sizes[it] ?: 0L }
        val remaining = (bytesByHike[hikeId] ?: 0L) - freed
        if (remaining > 0L && claims.claimCount(hikeId) > 0) bytesByHike[hikeId] = remaining else bytesByHike -= hikeId
    }

    /**
     * Deletes tiles no hike claims. One that will not go, or that a claim not read may name, is left
     * to the next sweep.
     */
    private fun deleteTiles(keys: Set<KeptTileKey>) {
        for (key in keys) {
            if (isEveryClaimKnown()) tileFile(key).delete()
            val size = sizes.remove(key) ?: continue
            bytesBySource.merge(key.source, -size, Long::plus)
            if ((bytesBySource[key.source] ?: 0L) <= 0L) bytesBySource -= key.source
        }
    }

    private fun isUnread(hikeId: HikeId): Boolean = isClaimsFolderUnread || hikeId in unreadHikes

    private fun isEveryClaimKnown(): Boolean = !isClaimsFolderUnread && unreadHikes.isEmpty()

    private fun readFromDisk() {
        val files = listClaimFiles()
        isClaimsFolderUnread = files == null
        files.orEmpty().forEach(::readClaimFile)
        sweepUnclaimedTiles()
    }

    /** Every claim file, none when nothing made their folder yet, or `null` when it cannot be read. */
    private fun listClaimFiles(): List<File>? = try {
        Files.newDirectoryStream(claimsDir.toPath()).use { files -> files.map(Path::toFile) }
    } catch (_: NoSuchFileException) {
        emptyList()
    } catch (_: IOException) {
        null
    } catch (_: DirectoryIteratorException) {
        null // The folder opened, and reading on in it failed.
    }

    /**
     * One hike's claims. A file no hike can be read from (a crash's temporary file, a name that
     * does not decode) is deleted; one that cannot be read now is left for the next launch, its hike
     * in [unreadHikes]. Lines that name no tile (a crash's half line, a map no longer kept) are
     * dropped from the file.
     */
    private fun readClaimFile(file: File) {
        val hikeId = file.name.takeIf { it.endsWith(CLAIMS_SUFFIX) }?.let { hikeIdOf(it.removeSuffix(CLAIMS_SUFFIX)) }
        if (hikeId == null) {
            file.delete()
        } else {
            val lines = try {
                readClaimLines(file)
            } catch (_: IOException) {
                unreadHikes += hikeId
                emptyList()
            }
            val keys = lines.mapNotNull(::parseClaimLine)
            keys.forEach { key -> restoreClaim(hikeId, key) }
            if (keys.size < lines.count { it.isNotBlank() }) rewriteClaimFile(hikeId, keys.toSet())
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

    /** Deletes every tile no hike claims, unless a claim that could not be read may name it. */
    private fun sweepUnclaimedTiles() {
        if (!isEveryClaimKnown()) return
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
            hasUnreadClaims = !isEveryClaimKnown()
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
