package app.openhikes.watch

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WatchTrailSender
import app.openhikes.core.location.TrailJunctionProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.WatchTrailPackaging
import app.openhikes.core.model.WatchTrailPacking
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailSendOutcome
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone's half of trails on the watch: *Send to watch* from a hike's screen, and the answers
 * to a watch asking whether the trails it keeps are current.
 *
 * A trail crosses whole, in one `MessageClient` message to nearby watches only
 * ([WatchTrailPackaging] says how it is made to fit). It is reported sent only when a watch says
 * it keeps that revision ([WatchLinkPaths.TRAIL_RECEIVED]), so a message lost on the way, or a
 * watch app too old to read it, reads as not reached rather than sent.
 *
 * The phone keeps no list of what it sent. The hike library is the one authority: a watch's check
 * is answered with [WatchLinkPaths.TRAIL_GONE] for hikes deleted here, and with a refreshed trail
 * for one whose route, name, or junctions changed. A check or a receipt from a node that is not
 * nearby is not answered.
 *
 * Nor is anything on a launch whose library could not be opened ([LibraryStorage]): its empty
 * stand-in would answer every trail the watch keeps as gone, and the watch would delete them all. It
 * offers no sending either, as no watch reads as nearby: a trail sent from the stand-in is gone with
 * the launch, and on its way onto the watch it could push off a real one.
 */
@Singleton
class WatchTrailLink @Inject constructor(
    private val link: WearableMessageLink,
    private val hikeRepository: HikeRepository,
    private val junctionProvider: TrailJunctionProvider,
    private val userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) : WatchTrailSender {
    private val started = AtomicBoolean(false)
    private val receipts = MutableStateFlow<Set<WatchTrailReceipt>>(emptySet())

    override val isWatchNearby: Flow<Boolean> = flow {
        if (!libraryStorage.isDurable()) {
            emit(false)
            return@flow
        }
        while (true) {
            emit(link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY).isNotEmpty())
            delay(NEARBY_RECHECK_MILLIS)
        }
    }.distinctUntilChanged()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            link.messages.collect { message -> applicationScope.launch { handle(message) } }
        }
    }

    override suspend fun send(hikeId: HikeId): WatchTrailSendOutcome {
        if (!libraryStorage.isDurable()) return WatchTrailSendOutcome.UNREACHABLE
        val packing = pack(hikeId, requireJunctions = false)
        val trail = (packing as? WatchTrailPacking.Packed)?.trail
        val payload = trail?.let { WatchLinkCodec.encodeTrail(it) }
        return when {
            packing == null || packing == WatchTrailPacking.NoLine -> WatchTrailSendOutcome.NO_TRAIL
            trail == null || payload == null -> WatchTrailSendOutcome.TOO_LONG
            deliver(WatchTrailReceipt.of(trail), payload) -> WatchTrailSendOutcome.SENT
            else -> WatchTrailSendOutcome.UNREACHABLE
        }
    }

    /** Hands [payload] to every nearby watch; `true` once one says it keeps [receipt]. */
    private suspend fun deliver(receipt: WatchTrailReceipt, payload: ByteArray): Boolean {
        receipts.update { it - receipt }
        val watches = link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)
        val handed = watches.map { link.send(it, WatchLinkPaths.TRAIL, payload) }.any { it }
        val kept = handed && withTimeoutOrNull(RECEIPT_TIMEOUT_MILLIS) { receipts.first { receipt in it } } != null
        receipts.update { it - receipt }
        return kept
    }

    private suspend fun handle(message: WearableMessage) {
        when (message.path) {
            WatchLinkPaths.TRAIL_RECEIVED -> WatchLinkCodec.decodeTrailReceipt(message.payload)?.let { receipt ->
                if (isNearby(message.sourceNodeId)) receipts.update { it + receipt }
            }
            WatchLinkPaths.TRAIL_CHECK -> WatchLinkCodec.decodeTrailCheck(message.payload)?.let { held ->
                if (isNearby(message.sourceNodeId) && libraryStorage.isDurable()) {
                    answerCheck(message.sourceNodeId, held)
                }
            }
        }
    }

    private suspend fun answerCheck(nodeId: String, held: List<WatchTrailReceipt>) {
        val gone = mutableListOf<String>()
        for (copy in held) {
            when (val packing = pack(HikeId(copy.hikeId), requireJunctions = true)) {
                null -> if (hikeRepository.observeHike(HikeId(copy.hikeId)).first() == null) gone += copy.hikeId
                WatchTrailPacking.NoLine -> gone += copy.hikeId
                WatchTrailPacking.TooLong -> Unit
                is WatchTrailPacking.Packed -> if (packing.trail.revision != copy.revision) {
                    WatchLinkCodec.encodeTrail(packing.trail, isRefresh = true)?.let { payload ->
                        link.send(nodeId, WatchLinkPaths.TRAIL, payload)
                    }
                }
            }
        }
        if (gone.isNotEmpty()) link.send(nodeId, WatchLinkPaths.TRAIL_GONE, WatchLinkCodec.encodeTrailsGone(gone))
    }

    /**
     * The hike's trail packed for the watch, or `null` when the hike is gone, or when
     * [requireJunctions] and its junctions could not be read in time: a refresh never replaces a
     * kept trail with one that lost its junction warnings to a slow read.
     */
    private suspend fun pack(hikeId: HikeId, requireJunctions: Boolean): WatchTrailPacking? {
        val hike = hikeRepository.observeHike(hikeId).first() ?: return null
        val unit = runCatching { userSettingsRepository.userSettings.first().distanceUnit }
            .getOrDefault(DistanceUnit.METRIC)
        val sentAt = clock.now().toEpochMilli()
        return withContext(defaultDispatcher) {
            val profile = RouteProfile.from(hike.route)
            val junctions = junctionsAlong(profile) ?: if (requireJunctions) return@withContext null else emptyList()
            WatchTrailPackaging.pack(
                hikeId = hike.id.value,
                title = hike.displayTitle,
                route = hike.route,
                junctions = junctions,
                lengthMeters = hike.distanceMeters,
                sentAtEpochMillis = sentAt,
                distanceUnit = unit
            )
        }
    }

    /**
     * The junctions the phone would warn of on this trail, or `null` when the graph cannot be
     * read in time. A send then goes without them rather than holding the hiker up.
     */
    private suspend fun junctionsAlong(profile: RouteProfile): List<TrailJunction>? =
        if (profile.coordinates.size < 2) {
            emptyList()
        } else {
            withTimeoutOrNull(JUNCTION_READ_TIMEOUT_MILLIS) { junctionProvider.junctionsAlong(profile).junctions }
        }

    private suspend fun isNearby(nodeId: String): Boolean = nodeId in link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)

    companion object {
        const val NEARBY_RECHECK_MILLIS = 30_000L
        const val RECEIPT_TIMEOUT_MILLIS = 10_000L
        const val JUNCTION_READ_TIMEOUT_MILLIS = 20_000L
    }
}
