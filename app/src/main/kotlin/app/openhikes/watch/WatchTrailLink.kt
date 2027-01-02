package app.openhikes.watch

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchTrailStampStore
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.common.watch.isNearbyWatch
import app.openhikes.core.common.watch.sendToNearbyPeers
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WatchTrailSender
import app.openhikes.core.location.TrailJunctionProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.WatchTrailPackaging
import app.openhikes.core.model.WatchTrailPacking
import app.openhikes.core.model.WatchTrailReceipt
import app.openhikes.core.model.WatchTrailSendOutcome
import app.openhikes.core.model.toTrailRuns
import java.io.IOException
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * The watch keeps the copy with the later stamp, so no two copies get the same one and none gets an
 * earlier one than the copy before, even when this phone's clock is put back ([nextStamp]).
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
    private val stampStore: WatchTrailStampStore,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) : WatchTrailSender {
    private val started = AtomicBoolean(false)
    private val stamping = Mutex()
    private var lastStamp = 0L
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
        val packing = (pack(hikeId, requireCompleteJunctions = false) as? PackResult.Ready)?.packing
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
        val handed = link.sendToNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, WatchLinkPaths.TRAIL, payload)
        val kept = handed && withTimeoutOrNull(RECEIPT_TIMEOUT_MILLIS) { receipts.first { receipt in it } } != null
        receipts.update { it - receipt }
        return kept
    }

    private suspend fun handle(message: WearableMessage) {
        when (message.path) {
            WatchLinkPaths.TRAIL_RECEIVED -> WatchLinkCodec.decodeTrailReceipt(message.payload)?.let { receipt ->
                if (link.isNearbyWatch(message.sourceNodeId)) receipts.update { it + receipt }
            }
            WatchLinkPaths.TRAIL_CHECK -> WatchLinkCodec.decodeTrailCheck(message.payload)?.let { held ->
                if (link.isNearbyWatch(message.sourceNodeId) && libraryStorage.isDurable()) {
                    answerCheck(message.sourceNodeId, held)
                }
            }
        }
    }

    private suspend fun answerCheck(nodeId: String, held: List<WatchTrailReceipt>) {
        val gone = mutableListOf<String>()
        for (copy in held) {
            when (val result = pack(HikeId(copy.hikeId), requireCompleteJunctions = true)) {
                PackResult.Gone -> gone += copy.hikeId
                PackResult.IncompleteJunctions -> Unit
                is PackResult.Ready -> handlePackedCheck(nodeId, copy, result.packing, gone)
            }
        }
        if (gone.isNotEmpty()) {
            val payload = WatchLinkCodec.encodeTrailsGone(gone)
            if (link.isNearbyWatch(nodeId)) link.send(nodeId, WatchLinkPaths.TRAIL_GONE, payload)
        }
    }

    private suspend fun handlePackedCheck(
        nodeId: String,
        copy: WatchTrailReceipt,
        packing: WatchTrailPacking,
        gone: MutableList<String>
    ) {
        when (packing) {
            WatchTrailPacking.NoLine -> gone += copy.hikeId
            WatchTrailPacking.TooLong -> Unit
            is WatchTrailPacking.Packed -> if (packing.trail.revision != copy.revision) {
                WatchLinkCodec.encodeTrail(packing.trail, isRefresh = true)?.let { payload ->
                    if (link.isNearbyWatch(nodeId)) link.send(nodeId, WatchLinkPaths.TRAIL, payload)
                }
            }
        }
    }

    /**
     * The hike's trail packed for the watch: [PackResult.Gone] when the hike is no longer in the
     * library, [PackResult.IncompleteJunctions] when [requireCompleteJunctions] and the trail graph
     * could not be read in full (timeout, missing graph, or partial coverage) so a refresh never
     * downgrades a kept trail's junction warnings, or [PackResult.Ready] with the packing outcome.
     *
     * A hike deleted while its junctions were being read is [PackResult.Gone]: an incomplete read
     * looks the hike up again, so the watch hears of the deletion in this answer, not the next one.
     */
    private suspend fun pack(hikeId: HikeId, requireCompleteJunctions: Boolean): PackResult {
        val hike = hikeRepository.observeHike(hikeId).first() ?: return PackResult.Gone
        val result = packHike(hike, requireCompleteJunctions)
        val deletedMeanwhile = result == PackResult.IncompleteJunctions &&
            hikeRepository.observeHike(hikeId).first() == null
        return if (deletedMeanwhile) PackResult.Gone else result
    }

    private suspend fun packHike(hike: Hike, requireCompleteJunctions: Boolean): PackResult {
        val unit = runCatching { userSettingsRepository.userSettings.first().distanceUnit }
            .getOrDefault(DistanceUnit.METRIC)
        val sentAt = nextStamp()
        return withContext(defaultDispatcher) {
            // A line with nothing walked is answered before any graph read, so a refresh reports it
            // gone even when the graph is missing.
            if (hike.route.toTrailRuns().walkedRuns.isEmpty()) {
                return@withContext PackResult.Ready(WatchTrailPacking.NoLine)
            }
            val profile = RouteProfile.from(hike.route)
            val read = junctionsAlong(profile)
            if (requireCompleteJunctions && read?.coverage != TrailJunctionCoverage.COMPLETE) {
                PackResult.IncompleteJunctions
            } else {
                PackResult.Ready(
                    WatchTrailPackaging.pack(
                        hikeId = hike.id.value,
                        title = hike.displayTitle,
                        route = hike.route,
                        junctions = read?.junctions.orEmpty(),
                        lengthMeters = hike.distanceMeters,
                        sentAtEpochMillis = sentAt,
                        distanceUnit = unit
                    )
                )
            }
        }
    }

    /**
     * The phone's clock, or the last stamp and a millisecond where the clock is not past it. A clock
     * that was years ahead once leaves a stamp that far ahead, and the next ones count up from there.
     * When the stamp cannot be kept, the trail still goes, later than every one since the app started.
     */
    private suspend fun nextStamp(): Long = stamping.withLock {
        val now = clock.now().toEpochMilli()
        // Past the largest Long the sum is negative, so the clock starts the count anew.
        val next = { kept: Long -> maxOf(now, maxOf(kept, lastStamp) + 1L) }
        val stamp = try {
            stampStore.update(next)
        } catch (_: IOException) {
            next(lastStamp)
        }
        lastStamp = stamp
        stamp
    }

    /**
     * The junctions the phone would warn of on this trail and how much of the line the graph
     * covered, or `null` when the graph cannot be read in time. An explicit send goes with whatever
     * was read rather than holding the hiker up; a refresh requires [TrailJunctionCoverage.COMPLETE].
     */
    private suspend fun junctionsAlong(profile: RouteProfile): TrailJunctionRead? = if (profile.coordinates.size < 2) {
        TrailJunctionRead(emptyList())
    } else {
        withTimeoutOrNull(JUNCTION_READ_TIMEOUT_MILLIS) { junctionProvider.junctionsAlong(profile) }
    }

    private sealed interface PackResult {
        data object Gone : PackResult
        data object IncompleteJunctions : PackResult
        data class Ready(val packing: WatchTrailPacking) : PackResult
    }

    companion object {
        const val NEARBY_RECHECK_MILLIS = 30_000L
        const val RECEIPT_TIMEOUT_MILLIS = 10_000L
        const val JUNCTION_READ_TIMEOUT_MILLIS = 20_000L
    }
}
