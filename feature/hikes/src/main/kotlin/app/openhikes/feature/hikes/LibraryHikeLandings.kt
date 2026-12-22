package app.openhikes.feature.hikes

import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.HikeLandings
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapFocusToken
import app.openhikes.core.model.HikeSummary
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

/** [HikeLandings] by way of [GpxImportLandings], so a hike from another screen lands as an imported file's does. */
internal class LibraryHikeLandings @Inject constructor(
    private val mapFocusGate: MapFocusGate,
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val landings: GpxImportLandings
) : HikeLandings {
    override fun claim(): MapFocusToken = mapFocusGate.claim(underWay())

    override fun holds(focus: MapFocusToken): Boolean = mapFocusGate.holds(focus, underWay())

    override fun land(focus: MapFocusToken, hike: HikeSummary) = landings.land(GpxImportLanding(focus, listOf(hike)))

    private fun underWay() = activityUnderWay(recordingController.state.value, trailWalkController.sessionState.value)
}

@Module
@InstallIn(SingletonComponent::class)
internal interface HikeLandingsModule {
    @Binds
    fun bindHikeLandings(impl: LibraryHikeLandings): HikeLandings
}
