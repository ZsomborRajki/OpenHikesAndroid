package app.openhikes.wear.complication

import android.os.RemoteException
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.MainDispatcher
import app.openhikes.wear.record.WatchDistanceUnitSource
import dagger.hilt.android.AndroidEntryPoint
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The hike under way on the watch face: the system asks here when a face shows the complication, and
 * whenever [WatchComplicationSync] has it ask. It never asks by itself on a schedule
 * (`UPDATE_PERIOD_SECONDS` is 0): the app knows when something changed, and the schedule would start
 * its process all day long for a face with nothing to say.
 *
 * Every request is answered with data, never with `null`, which would leave the face what it had. Each
 * answer is read and sent in one go on the main thread, so the last one sent is the newest. One the
 * system is no longer there to take is dropped: it must not close the app, which may be recording.
 */
@AndroidEntryPoint
class HikeComplicationService : ComplicationDataSourceService() {
    @Inject
    lateinit var glances: WatchGlances

    @Inject
    lateinit var units: WatchDistanceUnitSource

    @Inject
    lateinit var clock: HikeClock

    @Inject
    @MainDispatcher
    lateinit var mainDispatcher: CoroutineDispatcher

    private val scope by lazy { CoroutineScope(SupervisorJob() + mainDispatcher) }

    override fun onComplicationRequest(request: ComplicationRequest, listener: ComplicationRequestListener) {
        scope.launch {
            val answer = answer(request)
            try {
                listener.onComplicationDataTimeline(answer)
            } catch (_: RemoteException) {
                // The system's side has died: there is nobody left to tell.
            }
        }
    }

    internal suspend fun answer(request: ComplicationRequest): ComplicationDataTimeline {
        val glance = glances.settled()
        return HikeComplicationData(this)
            .timeline(request.complicationType, glance, now = Instant.ofEpochMilli(clock.wallEpochMillis()))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        HikeComplicationData(this).preview(type, units.current())

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
