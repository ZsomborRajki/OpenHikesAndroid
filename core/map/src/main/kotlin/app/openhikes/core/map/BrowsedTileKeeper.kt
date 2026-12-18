package app.openhikes.core.map

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.UserSettings
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Where the OpenHikes vector tile providers hand the tiles they fetched to be kept, and read kept
 * ones back when the network cannot serve them.
 */
interface KeptVectorTiles {
    /** Offers [bytes], just fetched to draw the map, for keeping. Never blocks and never fails. */
    fun offer(key: KeptTileKey, bytes: ByteArray)

    /** The kept bytes of [key], or `null`. */
    suspend fun read(key: KeptTileKey): ByteArray?

    companion object {
        /** Keeps nothing and has nothing, for tests of the providers alone. */
        val None: KeptVectorTiles = object : KeptVectorTiles {
            override fun offer(key: KeptTileKey, bytes: ByteArray) = Unit

            override suspend fun read(key: KeptTileKey): ByteArray? = null
        }
    }
}

/** The hike tiles are kept for right now, and the ground around its line. */
data class KeepTarget(val hikeId: HikeId, val corridor: KeptTileCorridor)

/**
 * *Auto-Save Tiles*: keeps the tiles the map loads to draw the screen when they lie near the
 * selected hike's line, so that ground draws again with no signal.
 *
 * It keeps for one hike at a time, the one the deepest screen on the map selected, and only while
 * the hiker has the switch on. It never asks for a tile: the map asked, and this sees what came
 * back. Whether a tile is near enough is answered from memory on the thread that loaded it; the
 * writing is queued to a worker off it, so the map has its tile before anything is written. New
 * tiles queue to a bounded buffer that drops the oldest offers rather than hold bytes the disk
 * cannot keep up with: an offer dropped or a write failed costs nothing but that tile, which is
 * offered again the next time the map draws it. Fresh copies of tiles kept already queue without
 * a bound, as a provider's terms may allow keeping a tile only until a fresh one is downloaded.
 *
 * The corridor is rebuilt off the main thread whenever the selected hike's line changes, so an
 * edited line keeps around where it now runs. The store lets go of what the old line kept, and
 * refuses what was queued for it. A hike that let go of its tiles this launch (deleted, or its
 * tiles deleted by the hiker) claims again only once selected anew and read back from the library.
 *
 * On a launch whose library could not be opened nothing is kept: the hikes there are a temporary
 * stand-in's. On one whose library opened, the claims of hikes the library positively no longer
 * holds are let go of once, at launch: a hike deleted while its tiles could not be let go of (a
 * library restore that replaced it, a draft cleared as orphaned) does not keep them for ever.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class BrowsedTileKeeper internal constructor(
    private val store: KeptTileStore,
    switchSetting: Flow<Boolean>,
    selectedHikeId: Flow<HikeId?>,
    private val routeOf: (HikeId) -> Flow<List<RouteCoordinate>?>,
    onKeptStylesChanged: (Set<String>) -> Unit,
    private val isLibraryDurable: suspend () -> Boolean,
    private val scope: CoroutineScope,
    defaultDispatcher: CoroutineDispatcher
) : KeptVectorTiles {
    @Inject
    internal constructor(
        store: KeptTileStore,
        userSettingsRepository: UserSettingsRepository,
        hikeRepository: HikeRepository,
        mapClaimCoordinator: MapClaimCoordinator,
        basemapCoordinator: MapBasemapCoordinator,
        libraryStorage: LibraryStorage,
        @ApplicationScope scope: CoroutineScope,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
    ) : this(
        store = store,
        switchSetting = userSettingsRepository.userSettings
            .catch { exception -> if (exception is IOException) emit(UserSettings()) else throw exception }
            .map { it.autoSaveTilesEnabled },
        selectedHikeId = mapClaimCoordinator.activeClaim.map { it?.selectedHikeId },
        routeOf = { hikeId -> hikeRepository.observeHike(hikeId).map { it?.route } },
        onKeptStylesChanged = basemapCoordinator::onKeptStylesChanged,
        isLibraryDurable = libraryStorage::isDurable,
        scope = scope,
        defaultDispatcher = defaultDispatcher
    )

    private val offers = Channel<Offer>(capacity = OFFER_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val freshCopies = Channel<FreshCopy>(capacity = Channel.UNLIMITED)

    private val switchOn: StateFlow<Boolean> = switchSetting
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, initialValue = false)

    /** The hike being kept for and its corridor, or `null` while nothing is. */
    val target: StateFlow<KeepTarget?> = combine(
        switchOn,
        selectedHikeId.distinctUntilChanged()
    ) { on, hikeId -> hikeId.takeIf { on } }
        .distinctUntilChanged()
        .flatMapLatest { hikeId ->
            if (hikeId == null) {
                flowOf(null)
            } else {
                routeOf(hikeId)
                    .distinctUntilChanged()
                    .map { route -> route?.takeIf { mayKeepFor(hikeId) }?.let { targetOf(hikeId, it) } }
                    .catch { exception -> if (exception is IOException) emit(null) else throw exception }
                    .flowOn(defaultDispatcher)
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, initialValue = null)

    /** Whether the hiker has *Auto-Save Tiles* on. */
    val isSwitchOn: StateFlow<Boolean>
        get() = switchOn

    /**
     * Whether tiles of the OpenHikes map are kept on this device, so with no connection it asks
     * for them down to the deepest zoom they are kept at.
     */
    val keepsOpenHikesTiles: StateFlow<Boolean> = store.usage
        .map { usage -> usage.holds(KeptTileSource.OPENHIKES_BASEMAP) || usage.holds(KeptTileSource.OPENHIKES_EXTRAS) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, initialValue = false)

    init {
        scope.launch {
            for (copy in freshCopies) {
                // A failed write only means this copy is not kept; the next one is tried as ever.
                runCatching { store.refresh(copy.key, copy.bytes) }
            }
        }
        scope.launch {
            for (offer in offers) {
                runCatching { store.keep(offer.hikeId, offer.key, offer.bytes) }
            }
        }
        scope.launch {
            runCatching { store.load() }
            runCatching { letGoOfHikesTheLibraryNoLongerHolds() }
            store.usage
                .map { usage ->
                    KeptTileSource.entries
                        .filter { it.rasterStyleId != null && usage.holds(it) }
                        .mapNotNullTo(LinkedHashSet()) { it.rasterStyleId }
                }
                .distinctUntilChanged()
                .collect(onKeptStylesChanged)
        }
    }

    /** The hike [key] would be kept for if the map drew it now, or `null`. */
    fun claimingHike(key: KeptTileKey): HikeId? {
        val current = target.value ?: return null
        return current.hikeId.takeIf { key.source.keeps(key.z) && current.corridor.contains(key) }
    }

    /** Whether tiles of [source] are kept on this device for any hike. */
    fun holds(source: KeptTileSource): Boolean = store.usage.value.holds(source)

    /** Whether some hike keeps [key], from memory. */
    fun isKept(key: KeptTileKey): Boolean = store.isKept(key)

    override fun offer(key: KeptTileKey, bytes: ByteArray) {
        val hikeId = claimingHike(key) ?: return
        if (bytes.isEmpty()) return
        offers.trySend(Offer(hikeId, key, bytes))
    }

    /**
     * Queues keeping [key] for [hikeId], with its [bytes] when the map has them, without waiting:
     * a tile some hike keeps already is claimed with none.
     */
    fun offerKeep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?) {
        if (bytes != null && bytes.isEmpty()) return
        offers.trySend(Offer(hikeId, key, bytes))
    }

    /** Queues [bytes], just downloaded, to replace the kept copy of [key], if any hike keeps it. */
    fun offerFreshCopy(key: KeptTileKey, bytes: ByteArray) {
        if (bytes.isEmpty() || !store.isKept(key)) return
        freshCopies.trySend(FreshCopy(key, bytes))
    }

    override suspend fun read(key: KeptTileKey): ByteArray? = store.read(key)

    /**
     * Whether tiles may be kept for [hikeId] now: never on a launch whose library could not be
     * opened, and, for a hike that let go of its tiles this launch, only once the library, read
     * again now, still holds it.
     */
    private suspend fun mayKeepFor(hikeId: HikeId): Boolean {
        val mayKeep = when {
            !isLibraryDurable() -> false
            !store.hasReleased(hikeId) -> true
            else -> routeOf(hikeId).first() != null
        }
        if (mayKeep && store.hasReleased(hikeId)) store.readmit(hikeId)
        return mayKeep
    }

    private fun targetOf(hikeId: HikeId, route: List<RouteCoordinate>): KeepTarget? =
        KeptTileCorridor.around(route).takeUnless { it.isEmpty }?.let { KeepTarget(hikeId, it) }

    /**
     * Lets go, once a launch, of the tiles of hikes the library positively no longer holds. Only on
     * a launch whose library opened: a temporary stand-in is empty and says nothing about the hikes
     * on disk. A hike the library cannot be read for is left alone.
     */
    private suspend fun letGoOfHikesTheLibraryNoLongerHolds() {
        if (!isLibraryDurable()) return
        for (hikeId in store.usage.value.tilesByHike.keys) {
            val isGone = try {
                routeOf(hikeId).first() == null
            } catch (_: IOException) {
                false
            }
            if (isGone) store.releaseHike(hikeId)
        }
    }

    private class Offer(val hikeId: HikeId, val key: KeptTileKey, val bytes: ByteArray?)

    private class FreshCopy(val key: KeptTileKey, val bytes: ByteArray)

    private companion object {
        const val OFFER_BUFFER = 64
    }
}
