package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchJournalRead
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchWalk
import app.openhikes.wear.follow.WatchLocationSource
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

/** States, walks, and in-memory stand-ins for the watch's own recording. */
object WatchRecordingFixtures {
    const val START_MILLIS = 1_767_225_600_000L
    const val METERS_PER_DEGREE = 111_195.0

    fun active(
        walkId: String = "walk-1",
        distanceMeters: Double = 0.0,
        isPaused: Boolean = false,
        trailName: String? = null,
        activeMillis: Long = 754_000L,
        hasFix: Boolean = true
    ) = WatchRecordingState.Active(
        walkId = walkId,
        clock = WatchWalkClock(
            activeMillisAtAnchor = activeMillis,
            anchorEpochMillis = START_MILLIS,
            isRunning = !isPaused
        ),
        distanceMeters = distanceMeters,
        distanceUnit = DistanceUnit.METRIC,
        trailName = trailName,
        hasFix = hasFix
    )

    /** A walk of [points] fixes ten meters apart, five seconds apart. */
    fun walk(id: String = "walk-1", startedAt: Long = START_MILLIS, points: Int = 20): WatchWalk = WatchWalk(
        id = id,
        startedAtEpochMillis = startedAt,
        endedAtEpochMillis = startedAt + points * 5_000L + 1_000L,
        trailName = null,
        points = (0 until points).map { index ->
            RecordingPoint(
                latitude = 47.0 + index * 10.0 / METERS_PER_DEGREE,
                longitude = 19.0,
                timestampEpochMillis = startedAt + (index + 1) * 5_000L,
                horizontalAccuracyMeters = 5.0,
                flags = RecordingPointFlags.NONE
            )
        }
    )

    fun fixAt(epochMillis: Long, metersNorth: Double) = LocationFix(
        latitude = 47.0 + metersNorth / METERS_PER_DEGREE,
        longitude = 19.0,
        timestampEpochMillis = epochMillis,
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 500.0,
        verticalAccuracyMeters = 3.0
    )
}

/** [WatchJournalStore] in memory, as the file would hold it, with switches for a full disk. */
class InMemoryWatchJournalStore : WatchJournalStore {
    var bytes: ByteArray? = null
    var failWrites = false
    var failRemove = false

    val entries: List<WatchJournalEntry>
        get() = (bytes?.let(WatchJournalCodec::decode) as? WatchJournalRead.Entries)?.entries.orEmpty()

    override fun read(): WatchJournalRead? = bytes?.let(WatchJournalCodec::decode)

    override fun begin(began: WatchJournalEntry.Began) {
        if (failWrites) throw IOException("full")
        bytes = WatchJournalCodec.encodeLine(began)
    }

    override fun append(entry: WatchJournalEntry) {
        if (failWrites) throw IOException("full")
        val before = bytes ?: ByteArray(0)
        val separator = if (before.isNotEmpty() &&
            before.last() != '\n'.code.toByte()
        ) {
            "\n".encodeToByteArray()
        } else {
            ByteArray(0)
        }
        bytes = before + separator + WatchJournalCodec.encodeLine(entry)
    }

    override fun remove() {
        if (failRemove) throw IOException("stuck")
        bytes = null
    }
}

/** [WatchWalkOutbox] in memory, oldest first. */
class InMemoryWatchWalkOutbox : WatchWalkOutbox {
    private val walks = linkedMapOf<String, Pair<Long, ByteArray>>()
    var failWrites = false

    val walkIds: List<String>
        get() = waiting().map { it.walkId }

    fun walk(walkId: String): WatchWalk? = walks[walkId]?.second?.let(WatchWalkCodec::decode)

    override fun waiting(): List<WaitingWalk> = synchronized(walks) {
        walks.map { (id, entry) -> WaitingWalk(id, entry.first) }.sortedBy { it.startedAtEpochMillis }
    }

    override fun read(walkId: String): ByteArray? = synchronized(walks) { walks[walkId]?.second }

    override fun put(walk: WatchWalk) {
        if (failWrites) throw IOException("full")
        synchronized(walks) { walks.getOrPut(walk.id) { walk.startedAtEpochMillis to WatchWalkCodec.encode(walk) } }
    }

    override fun remove(walkId: String) {
        synchronized(walks) { walks.remove(walkId) }
    }
}

/** The watch's location, fed by the test, counting who listens. */
class FakeWatchLocationSource : WatchLocationSource {
    var precise = true
    var listeners = 0
        private set
    val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 64)

    override fun hasPreciseLocation(): Boolean = precise

    override fun fixes(): Flow<LocationFix> = fixes
        .onStart { listeners += 1 }
        .onCompletion { listeners -= 1 }
}

class FakeRecordingServiceStarter : RecordingServiceStarter {
    var starts = 0
        private set

    override fun start() {
        starts += 1
    }
}
