package app.openhikes.core.location

import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock

/** What the hiker finds in the notification shade: at most one interrupted recording and one walk. */
internal class FakeInterruptedHikeNotifier : InterruptedHikeNotifier {
    var recording: HikeInterruption? = null
    var walk: InterruptedHike? = null
    val told = ArrayList<InterruptedHike>()

    override fun tell(hike: InterruptedHike) {
        told += hike
        if (hike.walkedHikeId == null) recording = hike.why else walk = hike
    }

    override fun withdrawRecording() {
        recording = null
    }

    override fun withdrawWalk() {
        walk = null
    }
}

/** A library whose only content is the [walks] left in progress; `null` is one that cannot be read. */
internal class WalksInProgressRepository(var walks: List<TrailWalkRecord>? = emptyList()) :
    HikeRepository by LocalFakeHikeRepository() {
    override suspend fun getOpenWalksInProgress(): Result<List<TrailWalkRecord>> =
        walks?.let { Result.success(it) } ?: Result.failure(IllegalStateException("The library cannot be read"))
}

internal fun walkLeftFollowing(hikeId: String, clock: TestClock): TrailWalkRecord = TrailWalkRecord(
    hikeId = hikeId,
    startedAtEpochMillis = clock.now().toEpochMilli(),
    routeDistanceMeters = 9_300.0
)
