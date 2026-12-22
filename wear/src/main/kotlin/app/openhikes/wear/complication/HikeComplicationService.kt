package app.openhikes.wear.complication

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingTimelineComplicationDataSourceService
import app.openhikes.core.common.HikeClock
import app.openhikes.wear.record.WatchDistanceUnitSource
import dagger.hilt.android.AndroidEntryPoint
import java.time.Instant
import javax.inject.Inject

/**
 * The hike under way on the watch face: the system asks here when a face shows the complication, and
 * whenever [WatchComplicationSync] has it ask. It never asks by itself on a schedule
 * (`UPDATE_PERIOD_SECONDS` is 0): the app knows when something changed, and the schedule would start
 * its process all day long for a face with nothing to say.
 *
 * Every request is answered with data, never with `null`: on Android 16 and later the library waits
 * for an answer that `null` does not give, and stays bound to this service.
 */
@AndroidEntryPoint
class HikeComplicationService : SuspendingTimelineComplicationDataSourceService() {
    @Inject
    lateinit var glances: WatchGlances

    @Inject
    lateinit var units: WatchDistanceUnitSource

    @Inject
    lateinit var clock: HikeClock

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline {
        val glance = glances.settled()
        return HikeComplicationData(this)
            .timeline(request.complicationType, glance, now = Instant.ofEpochMilli(clock.wallEpochMillis()))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        HikeComplicationData(this).preview(type, units.current())
}
