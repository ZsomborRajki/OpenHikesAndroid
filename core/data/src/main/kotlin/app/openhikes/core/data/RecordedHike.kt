package app.openhikes.core.data

import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.TrailPoint
import java.time.ZoneId

/**
 * The hike a recording's save makes, as far as its name and its GPX file go, worked out without
 * the hike library: the draft store names the hikes it saves with it, and a recording kept unsaved
 * on a launch that could not open the library is shared as GPX through it, as the same file its
 * save will make.
 */
object RecordedHike {
    /** The title of a recording whose own came out blank. */
    const val DEFAULT_TITLE = "Hike"

    /** [title] within the hike title bounds, or [DEFAULT_TITLE] when nothing of it is left. */
    fun boundedTitle(title: String?): String = HikeTitle.bounded(title).orEmpty().ifBlank { DEFAULT_TITLE }

    /** The name the hiker typed, within the hike title bounds, or `null` for none. */
    fun boundedCustomName(customName: String?): String? = HikeTitle.bounded(customName)

    /**
     * The GPX file a recording saved as [hikeId] exports: the hike's name ([customName], else
     * [title]) on the file and its track, its start as the file's time and in the file name, and
     * the prepared line with each pause as a break between track segments. Places come from the
     * recording journal when available. Photos and their waypoints stay in the library.
     */
    fun gpx(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        prepared: PreparedRecording,
        zoneId: ZoneId = ZoneId.systemDefault(),
        places: List<GpxWaypoint> = emptyList()
    ): ExportedGpx = GpxExporter.export(
        Hike(
            id = hikeId,
            title = boundedTitle(title),
            customName = boundedCustomName(customName),
            distanceMeters = prepared.distanceMeters,
            durationSeconds = prepared.recordedSeconds,
            dateEpochMillis = startedAtEpochMillis,
            route = prepared.route,
            places = places.map { place ->
                TrailPoint(
                    id = "",
                    hikeId = hikeId,
                    coordinate = place.coordinate,
                    elevationMeters = place.elevationMeters,
                    name = place.name,
                    symbol = place.symbol,
                    note = place.note,
                    osm = place.osm
                )
            }
        ),
        zoneId
    )
}
