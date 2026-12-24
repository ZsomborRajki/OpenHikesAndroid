package app.openhikes.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.database.SQLException
import android.service.quicksettings.TileService
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.updateAll
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.TrailWidgetPins
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.quicksettings.HikeRecordingTileService
import dagger.Binds
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In-process monotonic refresh signal observed inside active [TrailGlanceWidget] and
 * [TrailStatsGlanceWidget] sessions so
 * time-based refreshes (such as 3-hour weather expiry) and explicit update triggers re-evaluate
 * widget policy even while Jetpack Glance reuses an existing session without rerunning `provideGlance`.
 */
@Singleton
class WidgetRefreshSignal @Inject constructor() {
    private val tickState = MutableStateFlow(0L)

    val tick: StateFlow<Long> = tickState.asStateFlow()

    fun bump() {
        tickState.update { it + 1L }
    }
}

/**
 * Production [WidgetUpdateDispatcher] driving Jetpack Glance updates, Quick Settings tile
 * listening requests, and WorkManager weather-expiry redraws.
 */
@Singleton
internal class GlanceWidgetUpdateDispatcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val snapshotStore: WidgetSnapshotStore,
    private val refreshSignal: WidgetRefreshSignal,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : WidgetUpdateDispatcher {
    override fun requestTrailWidgetUpdate() {
        refreshSignal.bump()
        applicationScope.launch(ioDispatcher) {
            updateEveryTrailWidget(context)
        }
    }

    override suspend fun requestTrailWidgetUpdateUnlessRecording(): Boolean {
        if (snapshotStore.loadRecording() != null) return false
        requestTrailWidgetUpdate()
        return true
    }

    /** Only the Trail Stats widget leads with the clock, and only one on a home screen is redrawn. */
    override fun requestRecordingClockRedraw() {
        applicationScope.launch(ioDispatcher) {
            if (!isPlaced(TrailStatsWidgetReceiver::class.java)) return@launch
            refreshSignal.bump()
            runCatching { TrailStatsGlanceWidget().updateAll(context) }
        }
    }

    override suspend fun isTrailWidgetPlaced(): Boolean = withContext(ioDispatcher) {
        isPlaced(TrailStatsWidgetReceiver::class.java) || isPlaced(TrailGlanceWidgetReceiver::class.java)
    }

    private fun isPlaced(receiver: Class<*>): Boolean = runCatching {
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, receiver)).isNotEmpty()
    }.getOrDefault(false)

    override fun requestQuickSettingsTileUpdate() {
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, HikeRecordingTileService::class.java)
            )
        }
    }

    override fun scheduleWeatherExpiryRefresh(expiresAtEpochMillis: Long) {
        val delayMillis = (expiresAtEpochMillis - clock.nowEpochMillis()).coerceAtLeast(MINIMUM_EXPIRY_DELAY_MILLIS)
        runCatching {
            val request = OneTimeWorkRequestBuilder<TrailWidgetExpiryWorker>()
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WEATHER_EXPIRY_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    override fun cancelWeatherExpiryRefresh() {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(WEATHER_EXPIRY_WORK_NAME)
        }
    }

    private companion object {
        const val WEATHER_EXPIRY_WORK_NAME = "openhikes_widget_weather_expiry"
        const val MINIMUM_EXPIRY_DELAY_MILLIS = 1_000L
    }
}

/**
 * When each placed trail widget is next drawn again with nothing new written: at the moment its
 * entry says what it draws changes by itself ([TrailWidgetEntry.nextRefreshAtEpochMillis]), such
 * as a walk's arrival passing or a walk that has stopped writing ceasing to read as live. Both the
 * Trail and the Trail Stats widgets ask for it from their shared session, after every drawing.
 *
 * One WorkManager job per widget, so a widget pinned to one trail never pushes back another's. A
 * later moment than the one already waiting is left alone: the earlier redraw comes first and asks
 * again. Like the weather expiry, it is a [TrailWidgetExpiryWorker], and it survives the process
 * dying (not a force stop, which cancels every job).
 *
 * On a phone with no storage left WorkManager cannot queue it. Such a moment is not counted as
 * waiting, so the widget's next drawing asks again, and [TrailWidgetLostRedraws] does at the next
 * start of the app.
 */
@Singleton
internal class TrailWidgetRedrawScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: OpenHikesClock
) {
    private val waiting = ConcurrentHashMap<Int, Long>()

    fun scheduleRedraw(appWidgetId: Int, atEpochMillis: Long) {
        val now = clock.nowEpochMillis()
        val pending = waiting[appWidgetId]
        if (pending != null && pending in now..atEpochMillis) return
        val asked = runCatching {
            val request = OneTimeWorkRequestBuilder<TrailWidgetExpiryWorker>()
                .setInitialDelay((atEpochMillis - now).coerceAtLeast(MINIMUM_DELAY_MILLIS), TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(appWidgetId), ExistingWorkPolicy.REPLACE, request)
        }
        val answer = asked.getOrNull()?.result ?: return
        waiting[appWidgetId] = atEpochMillis
        answer.addListener(
            { if (runCatching { answer.get() }.isFailure) waiting.remove(appWidgetId, atEpochMillis) },
            Runnable::run
        )
    }

    /** Whether a redraw of [appWidgetId] is queued, or `null` when WorkManager could not say. */
    suspend fun isRedrawQueued(appWidgetId: Int): Boolean? = try {
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkFlow(workName(appWidgetId))
            .first()
            .any { !it.state.isFinished }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SQLException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    /** Forgets widgets taken off the home screen. */
    fun cancel(appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            waiting.remove(appWidgetId)
            runCatching { WorkManager.getInstance(context).cancelUniqueWork(workName(appWidgetId)) }
        }
    }

    private fun workName(appWidgetId: Int) = "$REDRAW_WORK_PREFIX$appWidgetId"

    private companion object {
        const val REDRAW_WORK_PREFIX = "openhikes_widget_redraw_"
        const val MINIMUM_DELAY_MILLIS = 1_000L
    }
}

/**
 * Draws the placed trail widgets again at the start of the app if one of them has no redraw queued.
 * Every drawing queues the next ([TrailWidgetRedrawScheduler]), so a widget without one lost it:
 * WorkManager empties its queue to open its database again on a phone with no storage left, and
 * would leave the widget as it was drawn until Android's six-hour update.
 */
@Singleton
class TrailWidgetLostRedraws @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val redraws: TrailWidgetRedrawScheduler,
    private val updateDispatcher: WidgetUpdateDispatcher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    fun start() {
        applicationScope.launch(ioDispatcher) {
            val placed = placedTrailWidgetIds(context)
            if (placed.any { redraws.isRedrawQueued(it) == false }) updateDispatcher.requestTrailWidgetUpdate()
        }
    }
}

/** The Trail and Trail Stats widgets on the hiker's home screens, by their widget IDs. */
private fun placedTrailWidgetIds(context: Context): List<Int> = runCatching {
    val manager = AppWidgetManager.getInstance(context)
    listOf(TrailStatsWidgetReceiver::class.java, TrailGlanceWidgetReceiver::class.java)
        .flatMap { receiver -> manager.getAppWidgetIds(ComponentName(context, receiver)).asList() }
}.getOrDefault(emptyList())

/**
 * One-shot WorkManager worker redrawing every placed trail widget: at a weather reading's 3-hour
 * expiry boundary, so placed home screen widgets drop stale temperatures on time, and at the moment
 * [TrailWidgetRedrawScheduler] asks for, including inside active Glance sessions.
 */
@HiltWorker
class TrailWidgetExpiryWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val refreshSignal: WidgetRefreshSignal
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        refreshSignal.bump()
        updateEveryTrailWidget(applicationContext)
        return Result.success()
    }
}

/**
 * Redraws every placed Trail and Trail Stats widget. They show one subject between them, so a
 * change to it redraws both, and one that fails to redraw does not keep the other from it.
 */
internal suspend fun updateEveryTrailWidget(
    context: Context,
    update: suspend (GlanceAppWidget) -> Unit = { widget -> widget.updateAll(context) }
) {
    for (widget in listOf(TrailGlanceWidget(), TrailStatsGlanceWidget())) {
        try {
            update(widget)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Drawn at its next update; the other widget is drawn now regardless.
        }
    }
}

/**
 * Production Hilt bindings for home screen widget state and Quick Settings tile updates.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class WidgetModule {
    @Binds
    @Singleton
    internal abstract fun bindWidgetUpdateDispatcher(impl: GlanceWidgetUpdateDispatcher): WidgetUpdateDispatcher

    @Binds
    internal abstract fun bindInstalledTrailWidgetPins(impl: GlanceInstalledTrailWidgetPins): InstalledTrailWidgetPins

    @Binds
    @Singleton
    internal abstract fun bindTrailWidgetPins(impl: GlanceTrailWidgetPins): TrailWidgetPins
}
