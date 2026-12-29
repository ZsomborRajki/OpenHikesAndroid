package app.openhikes.core.data

import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteHeightSamples
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The Room library, as every screen and service uses it through [DurableLibraryHikeRepository], with
 * each save, edit, and deletion that changes what Health Connect should hold filed with [HealthConnectHikeExport].
 *
 * Filing happens in the repository rather than in the screens, so a recording stopped from the
 * Quick Settings tile, a route edit, heights filled in from map data, and a deletion from the
 * library or a hike's screen all keep Health Connect in step the same way. Each filing is made
 * before the change it is for, so a process ended between the two still leaves the change owed;
 * see `HikeHealthExport.kt`.
 */
@Singleton
internal class HealthConnectAwareHikeRepository @Inject constructor(
    private val library: OfflineFirstHikeRepository,
    private val healthExport: HealthConnectHikeExport
) : HikeRepository by library {
    override suspend fun finalizeRecordingDraft(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<FinalizedRecording> {
        var filed = false
        val saved = library.finalizeRecordingDraft(
            hikeId = hikeId,
            title = title,
            customName = customName,
            startedAtEpochMillis = startedAtEpochMillis,
            endedAtEpochMillis = endedAtEpochMillis,
            prepared = prepared
        ) {
            healthExport.fileFinishedRecording(hikeId)
            filed = true
        }
        if (filed && saved.getOrNull()?.generation != null) healthExport.settleLater(hikeId)
        return saved
    }

    override suspend fun applyRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        edited: EditedLine
    ): RouteEditOutcome = healthExport.fileChange(
        hikeId = hikeId,
        change = { library.applyRouteEdit(hikeId, expectedCurrentRoute, edited) },
        committed = { it is RouteEditOutcome.Saved }
    )

    override suspend fun revertRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>
    ): RouteEditOutcome = healthExport.fileChange(
        hikeId = hikeId,
        change = { library.revertRouteEdit(hikeId, expectedCurrentRoute) },
        committed = { it is RouteEditOutcome.Saved }
    )

    /**
     * Heights filled in from map data give a recording that had none its route's altitudes and its
     * climb, both of which its session carries. A fill that found nothing to do (`false`) puts back
     * the filing it made. One that failed may have landed first, its climb left to update, so it is
     * written as one that landed: the turn writes the hike as it is, either way.
     */
    override suspend fun fillHikeElevation(hikeId: HikeId, samples: RouteHeightSamples): Result<Boolean> =
        healthExport.fileChange(
            hikeId = hikeId,
            change = { library.fillHikeElevation(hikeId, samples) },
            committed = { it.getOrNull() != false },
            unchanged = { it.getOrNull() == false }
        )

    override suspend fun deleteHike(hikeId: HikeId): Result<Unit> = healthExport.fileChange(
        hikeId = hikeId,
        change = { library.deleteHike(hikeId) },
        committed = { it.isSuccess }
    )
}
