package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.TrailGraphCorridor
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegEnds
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * What the downloaded areas add to the trail graph, for a drawing that stays open while one
 * finishes downloading: Trail Maker asks again only for a leg drawn without a path whose ground an
 * area installed or updated since then now holds.
 */
interface TrailGraphCoverage {
    /**
     * Advances whenever an area is installed, updated, or removed. The same count the router's
     * [TrailGraphProvider.coverageRevision] reads, so an answer can be told apart by it.
     */
    val revisions: StateFlow<Long>

    /**
     * Whether an area's routing file opened after [sinceRevision] holds any of the trail graph the
     * router reads for [ends]. Reads the archives' directories off the caller's thread.
     */
    suspend fun gainedAlong(ends: TrailLegEnds, sinceRevision: Long): Boolean
}

@Singleton
internal class OfflineTrailGraphCoverage @Inject constructor(
    private val archives: OfflineCountryArchives,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : TrailGraphCoverage {
    override val revisions: StateFlow<Long>
        get() = archives.archiveRevision

    override suspend fun gainedAlong(ends: TrailLegEnds, sinceRevision: Long): Boolean = withContext(ioDispatcher) {
        // The squares the router reads for this leg, as OsmTrailLegRouter assembles them.
        val regions = TrailGraphCorridor.regionsCoveringRuns(
            runs = listOf(TrailGraphCorridor.corridorAlong(ends)),
            marginMeters = 0.0,
            maxRegions = TrailGraphProvider.MAX_ASSEMBLED_REGIONS
        )
        archives.routingGainedSince(sinceRevision, regions)
    }
}
