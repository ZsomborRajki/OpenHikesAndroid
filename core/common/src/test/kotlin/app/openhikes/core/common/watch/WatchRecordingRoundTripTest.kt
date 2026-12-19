package app.openhikes.core.common.watch

import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchRecordingSession
import app.openhikes.core.model.WatchWalk
import com.google.common.truth.Truth.assertThat
import java.util.Random
import org.junit.Test

/**
 * Whatever fix the watch keeps reads back, from its journal and in the walk the phone receives: the
 * writer and both readers apply one rule ([WatchWalk.isValidPoint]).
 */
class WatchRecordingRoundTripTest {
    private val start = 1_767_225_600_000L

    /** Values a location provider may report, the awkward ones included. */
    private val awkward = listOf(
        0.0,
        -0.0,
        360.0,
        359.99999999999994,
        720.0,
        -1.0,
        1e300,
        Double.NaN,
        Double.POSITIVE_INFINITY,
        Double.NEGATIVE_INFINITY,
        Double.MIN_VALUE
    )

    private fun Random.reading(typical: Double, spread: Double): Double? = when (nextInt(6)) {
        0 -> null
        1 -> awkward[nextInt(awkward.size)]
        else -> typical + (nextDouble() - 0.5) * spread
    }

    private fun Random.fix(at: Long, metersNorth: Double): LocationFix = LocationFix(
        latitude = if (nextInt(40) == 0) awkward[nextInt(awkward.size)] else 47.0 + metersNorth / 111_195.0,
        longitude = if (nextInt(40) == 0) 180.0 else 19.0,
        timestampEpochMillis = at,
        horizontalAccuracyMeters = if (nextInt(20) == 0) awkward[nextInt(awkward.size)] else 3.0 + nextDouble() * 10,
        elevationMeters = reading(500.0, 50.0),
        verticalAccuracyMeters = reading(5.0, 8.0),
        courseDegrees = reading(180.0, 360.0),
        courseAccuracyDegrees = reading(10.0, 20.0),
        speedMps = reading(1.3, 2.0)
    )

    @Test
    fun everyPointTheWatchKeepsReadsBackFromItsJournalAndFromTheWalkItSends() {
        repeat(SEEDS) { seed ->
            val random = Random(seed.toLong())
            val began = WatchJournalEntry.Began("walk-$seed", start, trailName = null)
            val session = WatchRecordingSession.begin(began)
            val journal = mutableListOf<WatchJournalEntry>(began)
            var at = start
            var meters = 0.0
            repeat(FIXES) {
                at += 5_000L
                meters += 7.0
                val point = session.admit(random.fix(at, meters), nowEpochMillis = at) ?: return@repeat
                val entry = WatchJournalEntry.Point(point)
                assertThat(session.apply(entry)).isTrue()
                journal += entry
            }
            val bytes = journal.map(WatchJournalCodec::encodeLine).reduce { all, line -> all + line }
            val read = WatchJournalCodec.decode(bytes) as WatchJournalRead.Entries
            val walk = session.finish(at)

            assertThat(read.entries).containsExactlyElementsIn(journal).inOrder()
            assertThat(WatchRecordingSession.replay(read.entries)?.finish(at)).isEqualTo(walk)
            assertThat(WatchWalkCodec.decode(WatchWalkCodec.encode(walk))).isEqualTo(walk)
        }
    }

    @Test
    fun aBearingOfAFullTurnIsKeptAsDueNorth() {
        val began = WatchJournalEntry.Began("walk-1", start, trailName = null)
        val session = WatchRecordingSession.begin(began)
        val fix = LocationFix(47.0, 19.0, start + 5_000L, 4.0, courseDegrees = 360.0, speedMps = 1.2)

        val point = checkNotNull(session.admit(fix, nowEpochMillis = start + 5_000L))

        assertThat(point.courseDegrees).isEqualTo(0.0)
        assertThat(WatchWalk.isValidPoint(point)).isTrue()
    }

    private companion object {
        const val SEEDS = 200
        const val FIXES = 120
    }
}
