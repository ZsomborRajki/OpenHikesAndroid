package app.openhikes.core.data

import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The [HikeRepository] every screen and service uses: the Room library, with each save, edit, and
 * deletion that changes what Health Connect should hold filed with [HealthConnectHikeExport].
 *
 * Filing happens in the repository rather than in the screens, so a recording stopped from the
 * Quick Settings tile, a route edit, and a deletion from the library or a hike's screen all keep
 * Health Connect in step the same way. Each filing is made before the change it is for, so a
 * process ended between the two still leaves the change owed; see `HikeHealthExport.kt`.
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
    ): Result<Hike> {
        healthExport.fileFinishedRecording(hikeId)
        val saved = library.finalizeRecordingDraft(
            hikeId = hikeId,
            title = title,
            customName = customName,
            startedAtEpochMillis = startedAtEpochMillis,
            endedAtEpochMillis = endedAtEpochMillis,
            prepared = prepared
        )
        if (saved.isSuccess) healthExport.settleLater(hikeId)
        return saved
    }

    override suspend fun applyRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>,
        edited: EditedLine
    ): RouteEditOutcome {
        healthExport.fileChange(hikeId)
        val outcome = library.applyRouteEdit(hikeId, expectedCurrentRoute, edited)
        if (outcome is RouteEditOutcome.Saved) healthExport.settleLater(hikeId)
        return outcome
    }

    override suspend fun revertRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<RouteCoordinate>
    ): RouteEditOutcome {
        healthExport.fileChange(hikeId)
        val outcome = library.revertRouteEdit(hikeId, expectedCurrentRoute)
        if (outcome is RouteEditOutcome.Saved) healthExport.settleLater(hikeId)
        return outcome
    }

    override suspend fun deleteHike(hikeId: HikeId): Result<Unit> {
        healthExport.fileChange(hikeId)
        val deleted = library.deleteHike(hikeId)
        if (deleted.isSuccess) healthExport.settleLater(hikeId)
        return deleted
    }
}
