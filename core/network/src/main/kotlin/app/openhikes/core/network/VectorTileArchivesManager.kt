package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.model.VectorTileSource
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Manages the active `tiles.openhikes.app` [VectorTileSource] resolved from the newer of the
 * bundled `VectorTileArchiveManifest.json` and the persisted manifest kept in `noBackupFilesDir`.
 *
 * Refreshes at most once per hour on foreground transitions, and after a 60-second cooldown when
 * a tile request receives HTTP `410 Gone` for a retired archive.
 *
 * A read of the manifest belongs to the application, not to whoever asked for it first: it runs in
 * the application scope, and everyone who needs one meanwhile waits for that one. A tile that leaves
 * the screen, or an activity a rotation ends, stops waiting at once, and the read goes on for the
 * others and for the next to ask. Only a read that got an answer or failed counts as one, never a
 * cancelled one.
 */
@Singleton
class VectorTileArchivesManager @Inject constructor(
    private val manifestDataSource: VectorTileManifestDataSource,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    @TileServerBaseUrl private val serverBaseUrl: String,
    @VectorArchivesFile private val stateFile: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val stateLock = Any()

    private val bundledManifest: VectorTileArchiveManifest = loadBundledManifest()
    private val language: String = Locale.getDefault().language.ifBlank { DEFAULT_LANGUAGE }

    private var currentManifest: VectorTileArchiveManifest
    private var sinceEpochMillis: Long
    private var lastReadAtMillis: Long? = null
    private var lastReadFailedFlag: Boolean = false

    /** The read of the manifest under way, or `null`. Answers whether it got the manifest. */
    private var reading: Deferred<Boolean>? = null

    private val activeSourceState: MutableStateFlow<VectorTileSource?>

    val activeSource: StateFlow<VectorTileSource?>
        get() = activeSourceState.asStateFlow()

    val lastReadFailed: Boolean
        get() = synchronized(stateLock) { lastReadFailedFlag }

    val archiveMovedAtMillis: Long
        get() = synchronized(stateLock) { sinceEpochMillis }

    init {
        val now = clock.nowEpochMillis()
        val kept = readKeptRecord()
        val initial = resolveInitial(
            bundled = bundledManifest,
            kept = kept,
            serverBaseUrl = serverBaseUrl,
            language = language,
            nowEpochMillis = now
        )
        currentManifest = initial?.manifest ?: bundledManifest
        sinceEpochMillis = initial?.sinceEpochMillis ?: now
        activeSourceState = MutableStateFlow(initial?.source)
        if (initial != null && initial != kept) {
            runCatching { writeKeptRecord(initial) }
        }
    }

    /**
     * Refreshes the tile server manifest if at least [FOREGROUND_REFRESH_INTERVAL_MILLIS] has elapsed.
     */
    suspend fun refresh(): Boolean = refreshIfDue(FOREGROUND_REFRESH_INTERVAL_MILLIS)

    /**
     * Checks whether the active source has moved away from [retiredSource]; if not, forces a
     * manifest refresh (throttled to [RETIRED_REFRESH_INTERVAL_MILLIS]) and returns `true` if moved.
     */
    suspend fun movedFrom(retiredSource: VectorTileSource): Boolean {
        if (activeSourceState.value != retiredSource) return true
        refreshIfDue(RETIRED_REFRESH_INTERVAL_MILLIS)
        return activeSourceState.value != retiredSource
    }

    /**
     * Adopts [manifest] if it is at least as new as the active revision and lists a compatible basemap.
     */
    suspend fun adopt(manifest: VectorTileArchiveManifest): Boolean {
        val nextSource = manifest.sourceOn(serverBaseUrl) ?: return false
        val applied = applyManifestLocked(manifest, nextSource, clock.nowEpochMillis())
        if (applied != null) {
            withContext(ioDispatcher) {
                runCatching { writeKeptRecord(applied.kept) }
            }
        }
        return applied?.moved == true
    }

    private data class AppliedManifest(val moved: Boolean, val kept: KeptVectorArchives)

    private fun applyManifestLocked(
        manifest: VectorTileArchiveManifest,
        nextSource: VectorTileSource,
        now: Long
    ): AppliedManifest? = synchronized(stateLock) {
        if (manifest.revision < currentManifest.revision) return null
        val moved = activeSourceState.value != nextSource
        if (moved) {
            sinceEpochMillis = now
            activeSourceState.value = nextSource
        }
        currentManifest = manifest
        AppliedManifest(
            moved = moved,
            kept = KeptVectorArchives(
                manifest = manifest,
                source = nextSource,
                sinceEpochMillis = sinceEpochMillis,
                language = language
            )
        )
    }

    /**
     * Returns whether a tile rendered at [storedAtEpochMillis] must be re-fetched due to an archive
     * move, language change, or backward system clock jump.
     */
    fun shouldRedraw(storedAtEpochMillis: Long): Boolean {
        val now = clock.nowEpochMillis()
        return synchronized(stateLock) {
            if (sinceEpochMillis > now) {
                sinceEpochMillis = now
            }
            sinceEpochMillis > storedAtEpochMillis || storedAtEpochMillis > now
        }
    }

    /**
     * Each caller asks the network policy for itself, off its own thread, so a caller refused the
     * network answers for no other: a tile told there is no newer archive leaves it alone for a while.
     */
    private suspend fun refreshIfDue(minIntervalMillis: Long): Boolean {
        val isAllowed = withContext(ioDispatcher) {
            tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed
        }
        return joinOrStartRead(minIntervalMillis, isAllowed)?.await() ?: false
    }

    /**
     * The read under way, or one started now, or `null` when the last ended within [minIntervalMillis]
     * or a new one is not allowed. Joining, those checks, and starting share [stateLock], so a caller
     * that comes as a read ends finds either that read or its time, and never starts a second.
     */
    private fun joinOrStartRead(minIntervalMillis: Long, isAllowed: Boolean): Deferred<Boolean>? {
        val read = synchronized(stateLock) {
            val last = lastReadAtMillis
            when {
                reading != null -> reading
                last != null && clock.nowEpochMillis() - last < minIntervalMillis -> null
                !isAllowed -> {
                    lastReadFailedFlag = true
                    null
                }

                else -> newLazyRead().also { created ->
                    reading = created
                    // On completion, not in the read itself, which never runs in a scope that has ended.
                    created.invokeOnCompletion { synchronized(stateLock) { reading = null } }
                }
            }
        }
        // Outside the lock, since a dispatcher may run it right here.
        read?.start()
        return read
    }

    private fun newLazyRead(): Deferred<Boolean> =
        applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) { readManifest() }

    private suspend fun readManifest(): Boolean {
        val fetched = runCatching { manifestDataSource.fetchManifest() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        // A call broken off by the scope's end may also say so as an I/O failure.
        currentCoroutineContext().ensureActive()
        val completedAt = clock.nowEpochMillis()
        synchronized(stateLock) {
            lastReadAtMillis = completedAt
            lastReadFailedFlag = fetched == null
        }
        if (fetched != null) adopt(fetched)
        return fetched != null
    }

    private fun readKeptRecord(): KeptVectorArchives? {
        if (!stateFile.isFile) return null
        return runCatching {
            json.decodeFromString(KeptVectorArchives.serializer(), stateFile.readText())
        }.getOrNull()
    }

    private fun writeKeptRecord(kept: KeptVectorArchives) {
        val parent = stateFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent, "${stateFile.name}.tmp")
        val payload = json.encodeToString(KeptVectorArchives.serializer(), kept).encodeToByteArray()
        FileOutputStream(tmp).use { out ->
            out.write(payload)
            out.flush()
            out.fd.sync()
        }
        try {
            Files.move(
                tmp.toPath(),
                stateFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun loadBundledManifest(): VectorTileArchiveManifest {
        val stream = VectorTileArchivesManager::class.java.getResourceAsStream(BUNDLED_MANIFEST_RESOURCE)
            ?: return FALLBACK_MANIFEST
        return runCatching {
            val raw = stream.use { it.readBytes().decodeToString() }
            json.decodeFromString(VectorTileArchiveManifest.serializer(), raw)
        }.getOrDefault(FALLBACK_MANIFEST)
    }

    @Serializable
    internal data class KeptVectorArchives(
        val manifest: VectorTileArchiveManifest,
        val source: VectorTileSource,
        val sinceEpochMillis: Long,
        val language: String
    )

    companion object {
        const val FOREGROUND_REFRESH_INTERVAL_MILLIS = 3_600_000L
        const val RETIRED_REFRESH_INTERVAL_MILLIS = 60_000L
        const val STATE_FILE_NAME = "VectorTileArchives.json"
        private const val DEFAULT_LANGUAGE = "en"
        private const val BUNDLED_MANIFEST_RESOURCE = "/manifests/VectorTileArchiveManifest.json"

        private val FALLBACK_MANIFEST = VectorTileArchiveManifest(
            version = VectorTileArchiveManifest.CURRENT_VERSION,
            revision = 1,
            basemaps = listOf(
                VectorTileArchiveManifest.BasemapArchive(
                    name = "planet-20261118",
                    schema = 4,
                    maximumZoom = 15
                )
            ),
            extras = listOf(
                VectorTileArchiveManifest.ExtrasArchive(
                    name = "extras-20261122-00",
                    generation = 2,
                    minimumZoom = 4
                )
            )
        )

        internal fun resolveInitial(
            bundled: VectorTileArchiveManifest,
            kept: KeptVectorArchives?,
            serverBaseUrl: String,
            language: String,
            nowEpochMillis: Long
        ): KeptVectorArchives? {
            val manifest = if (kept != null &&
                kept.manifest.revision >= bundled.revision &&
                kept.manifest.sourceOn(serverBaseUrl) != null
            ) {
                kept.manifest
            } else {
                bundled
            }
            val source = manifest.sourceOn(serverBaseUrl) ?: return null
            val since = if (kept != null && kept.matchesCurrent(source, language, nowEpochMillis)) {
                kept.sinceEpochMillis
            } else {
                nowEpochMillis
            }
            return KeptVectorArchives(
                manifest = manifest,
                source = source,
                sinceEpochMillis = since,
                language = language
            )
        }

        private fun KeptVectorArchives.matchesCurrent(
            source: VectorTileSource,
            language: String,
            nowEpochMillis: Long
        ): Boolean = this.source == source && this.language == language && sinceEpochMillis <= nowEpochMillis
    }
}
