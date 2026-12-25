package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchJournalRead
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.testing.WatchWalkFixtures
import app.openhikes.wear.follow.WatchLocationSource
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

/** States, walks, and in-memory stand-ins for the watch's own recording. */
object WatchRecordingFixtures {
    const val START_MILLIS = WatchWalkFixtures.START_MILLIS
    const val METERS_PER_DEGREE = WatchWalkFixtures.METERS_PER_DEGREE

    fun active(
        walkId: String = "walk-1",
        distanceMeters: Double = 0.0,
        climbMeters: Double? = null,
        averageSpeedMps: Double? = null,
        isPaused: Boolean = false,
        trailName: String? = null,
        activeMillis: Long = 754_000L,
        hasFix: Boolean = true,
        isAutoPaused: Boolean = false
    ) = WatchRecordingState.Active(
        walkId = walkId,
        clock = WatchWalkClock(
            activeMillisAtAnchor = activeMillis,
            anchorEpochMillis = START_MILLIS,
            isRunning = !isPaused && !isAutoPaused
        ),
        distanceMeters = distanceMeters,
        trailName = trailName,
        hasFix = hasFix,
        climbMeters = climbMeters,
        averageSpeedMps = averageSpeedMps,
        isAutoPaused = isAutoPaused
    )

    /** A walk of [points] fixes ten meters apart, five seconds apart. */
    fun walk(id: String = "walk-1", startedAt: Long = START_MILLIS, points: Int = 20): WatchWalk =
        WatchWalkFixtures.walk(id, startedAt, points)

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
    var failReads = false

    /** Runs as [begin] begins, before it fails or succeeds: what else the watch does meanwhile. */
    var beforeBegin: () -> Unit = {}

    /** Which [append] from now fails, once: 1 for the next, 0 for none. */
    var failAppendIn = 0

    /** Runs as [append] begins, before it fails or succeeds: what else the watch does meanwhile. */
    var beforeAppend: () -> Unit = {}

    /** Runs as [remove] begins, before it fails or succeeds: what else the watch does meanwhile. */
    var beforeRemove: () -> Unit = {}

    val entries: List<WatchJournalEntry>
        get() = (bytes?.let(WatchJournalCodec::decode) as? WatchJournalRead.Entries)?.entries.orEmpty()

    override fun read(): WatchJournalRead? {
        if (failReads) throw IOException("bad block")
        return bytes?.let(WatchJournalCodec::decode)
    }

    override fun begin(began: WatchJournalEntry.Began) {
        beforeBegin()
        if (failWrites) throw IOException("full")
        bytes = WatchJournalCodec.encodeLine(began)
    }

    override fun append(entries: List<WatchJournalEntry>) {
        beforeAppend()
        if (failWrites || (failAppendIn > 0 && --failAppendIn == 0)) throw IOException("full")
        val before = bytes ?: ByteArray(0)
        val separator = if (before.isNotEmpty() &&
            before.last() != '\n'.code.toByte()
        ) {
            "\n".encodeToByteArray()
        } else {
            ByteArray(0)
        }
        bytes = entries.map(WatchJournalCodec::encodeLine).fold(before + separator, ByteArray::plus)
    }

    override fun clear() {
        if (failWrites) throw IOException("full")
        bytes = ByteArray(0)
    }

    override fun remove() {
        beforeRemove()
        if (failRemove) throw IOException("stuck")
        bytes = null
    }
}

/** The watch's location, fed by the test, counting who listens and how often it was asked for. */
class FakeWatchLocationSource : WatchLocationSource {
    var precise = true

    /** Location's switch in the watch's settings. */
    val isOn = MutableStateFlow(true)
    var listeners = 0
        private set
    var timesAsked = 0
        private set
    val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 64)

    override fun hasPreciseLocation(): Boolean = precise

    override fun isLocationOn(): Boolean = isOn.value

    override fun locationOn(): Flow<Boolean> = isOn

    override fun fixes(): Flow<LocationFix> = fixes
        .onStart {
            listeners += 1
            timesAsked += 1
        }
        .onCompletion { listeners -= 1 }
}

class FakeRecordingServiceStarter : RecordingServiceStarter {
    var starts = 0
        private set

    /** When `true`, Android refuses the start, as it does for an app not in front. */
    var refuses = false

    /** Runs as a start is let through: what the service then tells the recorder, if anything yet. */
    var answer: () -> Unit = {}

    override fun start(): Boolean {
        starts += 1
        if (!refuses) answer()
        return !refuses
    }
}
